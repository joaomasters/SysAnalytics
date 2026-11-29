package com.sysanalytics.crm.integracao;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Regras puras da integração com o SysFlex (a sincronização ponta a ponta é testada contra um SysFlex de verdade). */
class IntegracaoSysflexTest {

    @Test
    void categoriasDoSysflexViramContaECustoDoDre() {
        // compra de mercadoria é o CMV do DRE: não vira custo, senão conta duas vezes
        assertThat(AplicadorSysflex.categoria("Materia-prima")).isEqualTo(new AplicadorSysflex.Categoria("MERCADORIA", null, "Matéria-prima"));
        assertThat(AplicadorSysflex.categoria("Matéria-prima").conta()).isEqualTo("MERCADORIA");
        assertThat(AplicadorSysflex.categoria("Insumos").tipoCusto()).isNull();
        assertThat(AplicadorSysflex.categoria("Infraestrutura")).extracting("conta", "tipoCusto").containsExactly("ALUGUEL", "FIXO");
        assertThat(AplicadorSysflex.categoria("Pessoal")).extracting("conta", "tipoCusto").containsExactly("PESSOAL", "FIXO");
        assertThat(AplicadorSysflex.categoria("Impostos")).extracting("conta", "tipoCusto").containsExactly("IMPOSTOS", "VARIAVEL");
        assertThat(AplicadorSysflex.categoria("Manutencao")).extracting("conta", "tipoCusto").containsExactly("SERVICOS", "VARIAVEL");
        // categoria nova ou vazia no SysFlex não trava a sincronização
        assertThat(AplicadorSysflex.categoria("Marketing digital")).extracting("conta", "tipoCusto").containsExactly("OUTROS", "VARIAVEL");
        assertThat(AplicadorSysflex.categoria(null).conta()).isEqualTo("OUTROS");
    }

    @Test
    void enderecoDaApiComOuSemApiNoFim() {
        assertThat(SysflexApi.api("https://x.up.railway.app")).isEqualTo("https://x.up.railway.app/api/integracao/v1");
        assertThat(SysflexApi.api("https://x.up.railway.app/api/")).isEqualTo("https://x.up.railway.app/api/integracao/v1");
    }

    @Test
    void chaveCifradaNaoFicaLegivelEVoltaIgual() {
        CifraChave cifra = new CifraChave("um-segredo-de-teste-com-mais-de-32-caracteres");
        String chave = "sfx_001_abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQ";
        String cifrada = cifra.cifrar(chave);
        assertThat(cifrada).doesNotContain("sfx_").isNotEqualTo(cifra.cifrar(chave)); // IV aleatório
        assertThat(cifra.decifrar(cifrada)).isEqualTo(chave);
        assertThatThrownBy(() -> new CifraChave("um-outro-segredo-de-teste-com-32-caracteres!").decifrar(cifrada))
                .hasMessageContaining("CRM_INTEGRACAO_SEGREDO");
    }
}
