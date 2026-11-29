package com.sysanalytics.crm.integracao;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.sql.Date;
import java.text.Normalizer;
import java.time.LocalDate;
import java.util.Locale;
import java.util.Set;

/**
 * Grava no modelo do SysAnalytics o estado atual de um registro do SysFlex (vindo do feed de mudanças).
 * Idempotente: aplicar a mesma mudança duas vezes dá o mesmo resultado (upsert pelas colunas sysflex_*).
 *
 * Mapeamento (o SysFlex é varejo de balcão, o SysAnalytics nasceu B2B):
 *  - venda FECHADA → faturamento (nota "SF-&lt;id&gt;"); cancelada → sai do faturamento.
 *    Venda sem cliente → cliente "Consumidor final"; operador do caixa → vendedor.
 *  - conta a receber (fiado) → título a receber + baixas; AGRUPADO (foi para uma fatura) sai, a fatura entra.
 *  - conta a pagar → conta a pagar + baixas; e, fora compras de mercadoria (que são o CMV do DRE),
 *    também um lançamento de custo na data de vencimento, que é o que o DRE e o dashboard somam como despesa.
 */
@Component
public class AplicadorSysflex {

    static final Set<String> STATUS_TITULO = Set.of("ABERTO", "PARCIAL", "PAGO", "CANCELADO");

    private final JdbcTemplate jdbc;

    public AplicadorSysflex(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Contexto(long empresaId, long usuarioSistemaId, long vendedorPadraoId, long clienteConsumidorId) {}

    /** Categoria do SysFlex → categoria de conta a pagar daqui, tipo do custo (null = mercadoria/CMV) e rótulo. */
    record Categoria(String conta, String tipoCusto, String rotulo) {}

    static Categoria categoria(String sysflex) {
        String c = sysflex == null ? "" : Normalizer.normalize(sysflex, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT).replaceAll("[^a-z]", "");
        return switch (c) {
            case "materiaprima" -> new Categoria("MERCADORIA", null, "Matéria-prima");
            case "insumos" -> new Categoria("MERCADORIA", null, "Insumos");
            case "utilidades" -> new Categoria("UTILIDADES", "FIXO", "Utilidades (água, luz, gás)");
            case "infraestrutura", "aluguel" -> new Categoria("ALUGUEL", "FIXO", "Aluguel e infraestrutura");
            case "manutencao" -> new Categoria("SERVICOS", "VARIAVEL", "Manutenção");
            case "pessoal" -> new Categoria("PESSOAL", "FIXO", "Pessoal");
            case "seguros" -> new Categoria("SERVICOS", "FIXO", "Seguros");
            case "impostos" -> new Categoria("IMPOSTOS", "VARIAVEL", "Impostos e taxas");
            default -> new Categoria("OUTROS", "VARIAVEL", "Outras despesas");
        };
    }

    public void aplicar(Contexto ctx, SysflexApi.Mudanca m) {
        JsonNode d = m.dados() == null || m.dados().isNull() ? null : m.dados();
        switch (m.entidade()) {
            case "cliente" -> { if (d != null) cliente(ctx, d); }
            case "venda" -> venda(ctx, m.id(), d);
            case "conta_receber" -> contaReceber(ctx, m.id(), d);
            case "conta_pagar" -> contaPagar(ctx, m.id(), d);
            default -> { /* entidade nova do SysFlex que ainda não usamos: ignora */ }
        }
    }

    // ------------------------------------------------------------------ cliente / vendedor

    long cliente(Contexto ctx, JsonNode d) {
        long id = d.get("id").asLong();
        String nome = corta(texto(d, "nome", "Cliente " + id), 160);
        String documento = texto(d, "documento", null);
        String cnpj = documento == null ? null : corta(documento.trim(), 18);
        if (cnpj == null || cnpj.isBlank() || jaUsado(ctx.empresaId(), cnpj, id)) cnpj = "SF-C" + id;
        LocalDate cadastro = d.hasNonNull("criadoEm") ? LocalDate.parse(d.get("criadoEm").asText().substring(0, 10)) : LocalDate.now();
        return jdbc.queryForObject("""
                INSERT INTO cliente (empresa_id, cnpj, razao_social, nome_fantasia, email, telefone, segmento,
                                     data_cadastro, vendedor_id, sysflex_id)
                VALUES (?, ?, ?, ?, ?, ?, 'Varejo', ?, ?, ?)
                ON CONFLICT (empresa_id, sysflex_id) WHERE sysflex_id IS NOT NULL DO UPDATE
                   SET cnpj = EXCLUDED.cnpj, razao_social = EXCLUDED.razao_social, nome_fantasia = EXCLUDED.nome_fantasia,
                       email = EXCLUDED.email, telefone = EXCLUDED.telefone
                RETURNING id""", Long.class,
                ctx.empresaId(), cnpj, nome, corta(nome, 120), corta(texto(d, "email", null), 160),
                corta(texto(d, "telefone", null), 20), Date.valueOf(cadastro), ctx.vendedorPadraoId(), id);
    }

    private boolean jaUsado(long empresaId, String cnpj, long sysflexId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM cliente WHERE empresa_id = ? AND cnpj = ? AND sysflex_id IS DISTINCT FROM ?",
                Integer.class, empresaId, cnpj, sysflexId);
        return n != null && n > 0;
    }

    private long clienteDe(Contexto ctx, JsonNode d, String campo) {
        if (d == null || !d.hasNonNull(campo)) return ctx.clienteConsumidorId();
        Long id = jdbc.query("SELECT id FROM cliente WHERE empresa_id = ? AND sysflex_id = ?",
                rs -> rs.next() ? rs.getLong(1) : null, ctx.empresaId(), d.get(campo).asLong());
        return id != null ? id : ctx.clienteConsumidorId();
    }

    private long vendedorDe(Contexto ctx, JsonNode d) {
        if (!d.hasNonNull("operadorId")) return ctx.vendedorPadraoId();
        long op = d.get("operadorId").asLong();
        String nome = corta(texto(d, "operadorNome", "Operador " + op), 120);
        return jdbc.queryForObject("""
                INSERT INTO vendedor (empresa_id, nome, email, carteira, sysflex_id) VALUES (?, ?, ?, 'Loja', ?)
                ON CONFLICT (empresa_id, sysflex_id) WHERE sysflex_id IS NOT NULL DO UPDATE SET nome = EXCLUDED.nome
                RETURNING id""", Long.class, ctx.empresaId(), nome, "operador-" + op + "@sysflex.local", op);
    }

    // ------------------------------------------------------------------ venda → faturamento

    void venda(Contexto ctx, long id, JsonNode d) {
        if (d == null || !"FECHADA".equals(texto(d, "status", null))) {
            jdbc.update("DELETE FROM faturamento WHERE empresa_id = ? AND sysflex_id = ?", ctx.empresaId(), id);
            return;
        }
        LocalDate dia = LocalDate.parse(d.get("dataVenda").asText().substring(0, 10));
        jdbc.update("""
                INSERT INTO faturamento (empresa_id, numero_nota, data_faturamento, valor_total, cliente_id, vendedor_id, sysflex_id)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (empresa_id, sysflex_id) WHERE sysflex_id IS NOT NULL DO UPDATE
                   SET data_faturamento = EXCLUDED.data_faturamento, valor_total = EXCLUDED.valor_total,
                       cliente_id = EXCLUDED.cliente_id, vendedor_id = EXCLUDED.vendedor_id""",
                ctx.empresaId(), "SF-" + id, Date.valueOf(dia), valor(d, "total"), clienteDe(ctx, d, "clienteId"),
                vendedorDe(ctx, d), id);
    }

    // ------------------------------------------------------------------ contas a receber

    void contaReceber(Contexto ctx, long id, JsonNode d) {
        String status = d == null ? null : texto(d, "status", null);
        BigDecimal valor = d == null ? BigDecimal.ZERO : valor(d, "valor");
        if (d == null || !STATUS_TITULO.contains(status) || valor.signum() <= 0) {
            jdbc.update("DELETE FROM titulo_receber WHERE empresa_id = ? AND sysflex_id = ?", ctx.empresaId(), id);
            return;
        }
        LocalDate emissao = data(d, "dataEmissao", LocalDate.now());
        Long tituloId = jdbc.queryForObject("""
                INSERT INTO titulo_receber (empresa_id, cliente_id, numero_documento, descricao, data_emissao, data_vencimento,
                                            valor, valor_pago, data_quitacao, status, criado_por_id, sysflex_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (empresa_id, sysflex_id) WHERE sysflex_id IS NOT NULL DO UPDATE
                   SET cliente_id = EXCLUDED.cliente_id, descricao = EXCLUDED.descricao, data_emissao = EXCLUDED.data_emissao,
                       data_vencimento = EXCLUDED.data_vencimento, valor = EXCLUDED.valor, valor_pago = EXCLUDED.valor_pago,
                       data_quitacao = EXCLUDED.data_quitacao, status = EXCLUDED.status
                RETURNING id""", Long.class,
                ctx.empresaId(), clienteDe(ctx, d, "clienteId"), "SF-R" + id, corta(texto(d, "descricao", null), 200),
                Date.valueOf(emissao), Date.valueOf(data(d, "dataVencimento", emissao)), valor,
                valor(d, "valorPago").min(valor).max(BigDecimal.ZERO), quitacao(d, status), status, ctx.usuarioSistemaId(), id);
        jdbc.update("DELETE FROM baixa_receber WHERE titulo_id = ?", tituloId);
        for (JsonNode b : d.path("baixas")) {
            if (valor(b, "valor").signum() <= 0) continue;
            jdbc.update("INSERT INTO baixa_receber (empresa_id, titulo_id, data_baixa, valor, forma_pagamento, usuario_id, sysflex_id)"
                            + " VALUES (?, ?, ?, ?, 'OUTRO', ?, ?)", ctx.empresaId(), tituloId,
                    Date.valueOf(data(b, "data", emissao)), valor(b, "valor"), ctx.usuarioSistemaId(), b.get("id").asLong());
        }
    }

    // ------------------------------------------------------------------ contas a pagar (+ custo do DRE)

    void contaPagar(Contexto ctx, long id, JsonNode d) {
        String status = d == null ? null : texto(d, "status", null);
        BigDecimal valor = d == null ? BigDecimal.ZERO : valor(d, "valor");
        jdbc.update("DELETE FROM custo WHERE empresa_id = ? AND sysflex_conta_id = ?", ctx.empresaId(), id);
        if (d == null || !STATUS_TITULO.contains(status) || valor.signum() <= 0) {
            jdbc.update("DELETE FROM conta_pagar WHERE empresa_id = ? AND sysflex_id = ?", ctx.empresaId(), id);
            return;
        }
        Categoria cat = categoria(texto(d, "categoria", null));
        LocalDate emissao = data(d, "dataEmissao", LocalDate.now());
        LocalDate vencimento = data(d, "dataVencimento", emissao);
        Long contaId = jdbc.queryForObject("""
                INSERT INTO conta_pagar (empresa_id, fornecedor_id, numero_documento, descricao, categoria, data_emissao,
                                         data_vencimento, valor, valor_pago, data_quitacao, status, criado_por_id, sysflex_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (empresa_id, sysflex_id) WHERE sysflex_id IS NOT NULL DO UPDATE
                   SET fornecedor_id = EXCLUDED.fornecedor_id, descricao = EXCLUDED.descricao, categoria = EXCLUDED.categoria,
                       data_emissao = EXCLUDED.data_emissao, data_vencimento = EXCLUDED.data_vencimento, valor = EXCLUDED.valor,
                       valor_pago = EXCLUDED.valor_pago, data_quitacao = EXCLUDED.data_quitacao, status = EXCLUDED.status
                RETURNING id""", Long.class,
                ctx.empresaId(), fornecedor(ctx, texto(d, "fornecedor", null)), "SF-P" + id,
                corta(texto(d, "descricao", null), 200), cat.conta(), Date.valueOf(emissao), Date.valueOf(vencimento), valor,
                valor(d, "valorPago").min(valor).max(BigDecimal.ZERO), quitacao(d, status), status, ctx.usuarioSistemaId(), id);
        jdbc.update("DELETE FROM baixa_pagar WHERE conta_id = ?", contaId);
        for (JsonNode b : d.path("baixas")) {
            if (valor(b, "valor").signum() <= 0) continue;
            jdbc.update("INSERT INTO baixa_pagar (empresa_id, conta_id, data_pagamento, valor, forma_pagamento, usuario_id, sysflex_id)"
                            + " VALUES (?, ?, ?, ?, 'OUTRO', ?, ?)", ctx.empresaId(), contaId,
                    Date.valueOf(data(b, "data", vencimento)), valor(b, "valor"), ctx.usuarioSistemaId(), b.get("id").asLong());
        }
        if (cat.tipoCusto() != null && !"CANCELADO".equals(status)) {
            jdbc.update("INSERT INTO custo (empresa_id, descricao, categoria, tipo, periodicidade, data_lancamento, valor, sysflex_conta_id)"
                            + " VALUES (?, ?, ?, ?, 'MENSAL', ?, ?, ?)", ctx.empresaId(),
                    corta(texto(d, "descricao", cat.rotulo()), 160), cat.rotulo(), cat.tipoCusto(), Date.valueOf(vencimento), valor, id);
        }
    }

    private long fornecedor(Contexto ctx, String nome) {
        String n = nome == null || nome.isBlank() ? "Não informado" : corta(nome.trim(), 160);
        return jdbc.queryForObject("""
                INSERT INTO fornecedor (empresa_id, nome, sysflex_chave) VALUES (?, ?, ?)
                ON CONFLICT (empresa_id, sysflex_chave) WHERE sysflex_chave IS NOT NULL DO UPDATE SET nome = EXCLUDED.nome
                RETURNING id""", Long.class, ctx.empresaId(), n, n.toLowerCase(Locale.ROOT));
    }

    // ------------------------------------------------------------------ utilitários

    private static Date quitacao(JsonNode d, String status) {
        if (!"PAGO".equals(status)) return null;
        LocalDate dia = data(d, "dataPagamento", null);
        if (dia == null) {
            for (JsonNode b : d.path("baixas")) dia = data(b, "data", dia);
        }
        return dia == null ? null : Date.valueOf(dia);
    }

    private static String texto(JsonNode d, String campo, String padrao) {
        return d.hasNonNull(campo) && !d.get(campo).asText().isBlank() ? d.get(campo).asText() : padrao;
    }

    private static BigDecimal valor(JsonNode d, String campo) {
        return d.hasNonNull(campo) ? d.get(campo).decimalValue() : BigDecimal.ZERO;
    }

    private static LocalDate data(JsonNode d, String campo, LocalDate padrao) {
        return d.hasNonNull(campo) ? LocalDate.parse(d.get(campo).asText().substring(0, 10)) : padrao;
    }

    private static String corta(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
