package com.sysanalytics.crm.integracao;

import com.sysanalytics.crm.domain.Perfil;
import com.sysanalytics.crm.security.PoliticaSenha;
import com.sysanalytics.crm.security.UsuarioLogado;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Date;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Integração com o SysFlex: conecta uma empresa do SysFlex (pela chave de API dela) criando a empresa aqui, e
 * mantém os dados em dia lendo o feed de mudanças a cada poucos segundos (crm.sysflex.intervalo-ms).
 * Cada página do feed é aplicada numa transação junto com o avanço do cursor: ou entra tudo, ou nada.
 */
@Service
public class IntegracaoSysflexService {

    private static final Logger log = LoggerFactory.getLogger(IntegracaoSysflexService.class);
    static final int POR_PAGINA = 200;
    static final int PAGINAS_POR_RODADA = 25;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final SysflexApi api;
    private final AplicadorSysflex aplicador;
    private final CifraChave cifra;
    private final PasswordEncoder senhas;
    private final boolean ligada;
    private final AtomicBoolean rodando = new AtomicBoolean();

    public IntegracaoSysflexService(JdbcTemplate jdbc, TransactionTemplate tx, SysflexApi api, AplicadorSysflex aplicador,
                                    CifraChave cifra, PasswordEncoder senhas,
                                    @Value("${crm.sysflex.sincronizar:true}") boolean ligada) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.api = api;
        this.aplicador = aplicador;
        this.cifra = cifra;
        this.senhas = senhas;
        this.ligada = ligada;
    }

    public record Conectar(String baseUrl, String chave, String adminNome, String adminEmail, String adminSenha) {}

    public record Situacao(long empresaId, String empresaNome, String baseUrl, String codigoEmpresa, boolean ativa,
                           long cursor, long registrosAplicados, OffsetDateTime ultimoSyncEm,
                           OffsetDateTime ultimaMudancaEm, String ultimoErro, OffsetDateTime criadaEm) {}

    record Integracao(long empresaId, String baseUrl, String chaveCifrada, long cursor, AplicadorSysflex.Contexto ctx) {}

    // ------------------------------------------------------------------ conexão (tela de integrações)

    @Transactional(readOnly = true)
    public List<Situacao> listar() {
        UsuarioLogado eu = exigirAdmin();
        return jdbc.query("""
                SELECT i.*, e.nome AS empresa_nome FROM integracao_sysflex i JOIN empresa e ON e.id = i.empresa_id
                 WHERE i.empresa_id = ? OR i.conectada_por_empresa_id = ? ORDER BY i.criada_em""",
                (rs, n) -> new Situacao(rs.getLong("empresa_id"), rs.getString("empresa_nome"), rs.getString("base_url"),
                        rs.getString("codigo_empresa"), rs.getBoolean("ativa"), rs.getLong("cursor_mudancas"),
                        rs.getLong("registros_aplicados"), rs.getObject("ultimo_sync_em", OffsetDateTime.class),
                        rs.getObject("ultima_mudanca_em", OffsetDateTime.class), rs.getString("ultimo_erro"),
                        rs.getObject("criada_em", OffsetDateTime.class)),
                eu.empresaId(), eu.empresaId());
    }

    /**
     * Cria aqui a empresa do SysFlex dona da chave (com o administrador informado) e começa a sincronizar do
     * início do histórico. A chave é conferida no SysFlex antes de gravar qualquer coisa.
     */
    @Transactional
    public Situacao conectar(Conectar c) {
        UsuarioLogado eu = exigirAdmin();
        String baseUrl = obrigatorio(c.baseUrl(), "o endereço do SysFlex").replaceAll("/+$", "");
        if (!baseUrl.matches("^https?://.+")) throw new IllegalArgumentException("Informe o endereço do SysFlex com http:// ou https://.");
        String chave = obrigatorio(c.chave(), "a chave de integração");
        if (!chave.startsWith("sfx_")) throw new IllegalArgumentException("A chave de integração do SysFlex começa com sfx_.");
        String nome = obrigatorio(c.adminNome(), "o nome do administrador");
        String email = obrigatorio(c.adminEmail(), "o e-mail do administrador").toLowerCase(Locale.ROOT);
        PoliticaSenha.validar(c.adminSenha(), email, nome);
        if (contar("SELECT COUNT(*) FROM usuario WHERE lower(email) = ?", email) > 0) {
            throw new IllegalArgumentException("Já existe um usuário com o e-mail " + email + ".");
        }

        SysflexApi.Empresa remota = api.empresa(baseUrl, chave);
        if (contar("SELECT COUNT(*) FROM integracao_sysflex WHERE base_url = ? AND codigo_empresa = ?", baseUrl, remota.codigo()) > 0) {
            throw new IllegalArgumentException("A empresa " + remota.codigo() + " deste SysFlex já está conectada.");
        }
        String cnpj = remota.cnpj() == null || remota.cnpj().isBlank() ? "SYSFLEX-" + remota.codigo() : remota.cnpj();
        if (contar("SELECT COUNT(*) FROM empresa WHERE cnpj = ?", cnpj) > 0) {
            throw new IllegalArgumentException("Já existe uma empresa com o CNPJ " + cnpj + " no SysAnalytics.");
        }

        long empresaId = jdbc.queryForObject("INSERT INTO empresa (nome, cnpj) VALUES (?, ?) RETURNING id", Long.class,
                corta(remota.nome() == null ? "Empresa " + remota.codigo() : remota.nome(), 160), cnpj);
        long vendedor = jdbc.queryForObject("INSERT INTO vendedor (empresa_id, nome, email, carteira) VALUES (?, 'Loja', 'loja@sysflex.local', 'Loja') RETURNING id",
                Long.class, empresaId);
        long consumidor = jdbc.queryForObject("""
                INSERT INTO cliente (empresa_id, cnpj, razao_social, nome_fantasia, segmento, data_cadastro, vendedor_id)
                VALUES (?, 'CONSUMIDOR', 'Consumidor final', 'Consumidor final', 'Varejo', ?, ?) RETURNING id""",
                Long.class, empresaId, Date.valueOf(LocalDate.now()), vendedor);
        // dono dos títulos e baixas gravados pela integração: não faz login
        long sistema = jdbc.queryForObject("INSERT INTO usuario (empresa_id, nome, email, senha_hash, perfil, ativo) VALUES (?, ?, ?, ?, 'GESTOR', FALSE) RETURNING id",
                Long.class, empresaId, "Integração SysFlex", "integracao." + empresaId + "@sysflex.local", senhas.encode(UUID.randomUUID().toString()));
        jdbc.update("INSERT INTO usuario (empresa_id, nome, email, senha_hash, perfil, ativo) VALUES (?, ?, ?, ?, 'ADMIN', TRUE)",
                empresaId, corta(nome, 120), email, senhas.encode(c.adminSenha()));
        jdbc.update("""
                INSERT INTO integracao_sysflex (empresa_id, base_url, codigo_empresa, chave_cifrada, conectada_por_empresa_id,
                                                usuario_sistema_id, vendedor_padrao_id, cliente_consumidor_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)""",
                empresaId, baseUrl, remota.codigo(), cifra.cifrar(chave), eu.empresaId(), sistema, vendedor, consumidor);
        log.info("Integração SysFlex conectada: empresa {} ({}) → empresa {} aqui", remota.codigo(), remota.nome(), empresaId);
        return listar().stream().filter(s -> s.empresaId() == empresaId).findFirst().orElseThrow();
    }

    @Transactional
    public void ativar(long empresaId, boolean ativa) {
        UsuarioLogado eu = exigirAdmin();
        int n = jdbc.update("UPDATE integracao_sysflex SET ativa = ? WHERE empresa_id = ? AND (empresa_id = ? OR conectada_por_empresa_id = ?)",
                ativa, empresaId, eu.empresaId(), eu.empresaId());
        if (n == 0) throw new java.util.NoSuchElementException("Integração não encontrada.");
    }

    // ------------------------------------------------------------------ sincronização

    /** Roda sozinho a cada poucos segundos; uma rodada por vez. */
    @Scheduled(fixedDelayString = "${crm.sysflex.intervalo-ms:5000}", initialDelayString = "${crm.sysflex.atraso-inicial-ms:10000}")
    public void sincronizarTodas() {
        if (!ligada || !rodando.compareAndSet(false, true)) return;
        try {
            for (Integracao i : ativas()) sincronizar(i);
        } finally {
            rodando.set(false);
        }
    }

    List<Integracao> ativas() {
        return jdbc.query("SELECT * FROM integracao_sysflex WHERE ativa ORDER BY empresa_id", (rs, n) -> new Integracao(
                rs.getLong("empresa_id"), rs.getString("base_url"), rs.getString("chave_cifrada"), rs.getLong("cursor_mudancas"),
                new AplicadorSysflex.Contexto(rs.getLong("empresa_id"), rs.getLong("usuario_sistema_id"),
                        rs.getLong("vendedor_padrao_id"), rs.getLong("cliente_consumidor_id"))));
    }

    /** Lê o feed a partir do cursor até alcançar o SysFlex (ou o limite de páginas desta rodada). */
    void sincronizar(Integracao i) {
        long cursor = i.cursor();
        try {
            String chave = cifra.decifrar(i.chaveCifrada());
            for (int p = 0; p < PAGINAS_POR_RODADA; p++) {
                SysflexApi.Pagina pagina = api.mudancas(i.baseUrl(), chave, cursor, POR_PAGINA);
                if (pagina.mudancas().isEmpty() && pagina.cursor() <= cursor) break;
                long novo = Math.max(cursor, pagina.cursor());
                tx.executeWithoutResult(s -> {
                    pagina.mudancas().forEach(m -> aplicador.aplicar(i.ctx(), m));
                    jdbc.update("""
                            UPDATE integracao_sysflex SET cursor_mudancas = ?, registros_aplicados = registros_aplicados + ?,
                                   ultima_mudanca_em = now(), ultimo_sync_em = now(), ultimo_erro = NULL WHERE empresa_id = ?""",
                            novo, pagina.mudancas().size(), i.empresaId());
                });
                cursor = novo;
                if (!pagina.temMais()) break;
            }
            jdbc.update("UPDATE integracao_sysflex SET ultimo_sync_em = now(), ultimo_erro = NULL WHERE empresa_id = ?", i.empresaId());
        } catch (RuntimeException e) {
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            log.warn("Integração SysFlex da empresa {} parou no cursor {}: {}", i.empresaId(), cursor, msg);
            jdbc.update("UPDATE integracao_sysflex SET ultimo_sync_em = now(), ultimo_erro = ? WHERE empresa_id = ?",
                    corta(msg, 500), i.empresaId());
        }
    }

    // ------------------------------------------------------------------ utilitários

    private static UsuarioLogado exigirAdmin() {
        UsuarioLogado eu = UsuarioLogado.atual();
        if (eu.perfil() != Perfil.ADMIN) throw new AccessDeniedException("Somente administradores gerenciam integrações.");
        return eu;
    }

    private int contar(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    private static String obrigatorio(String v, String o) {
        if (v == null || v.isBlank()) throw new IllegalArgumentException("Informe " + o + ".");
        return v.trim();
    }

    private static String corta(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
