package com.sysanalytics.crm.integracao;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.List;

/** Cliente da API de integração do SysFlex (/api/integracao/v1), autenticado pela chave sfx_... da empresa. */
@Component
public class SysflexApi {

    private final RestClient http;

    public SysflexApi(RestClient.Builder builder) {
        SimpleClientHttpRequestFactory f = new SimpleClientHttpRequestFactory();
        f.setConnectTimeout((int) Duration.ofSeconds(5).toMillis());
        f.setReadTimeout((int) Duration.ofSeconds(30).toMillis());
        this.http = builder.requestFactory(f).build();
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Empresa(String codigo, String nome, String cnpj, long cursorAtual) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Mudanca(long seq, String entidade, long id, JsonNode dados) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Pagina(long cursor, boolean temMais, List<Mudanca> mudancas) {}

    public Empresa empresa(String baseUrl, String chave) {
        return chamar(() -> http.get().uri(api(baseUrl) + "/empresa")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + chave).retrieve().body(Empresa.class));
    }

    public Pagina mudancas(String baseUrl, String chave, long depois, int limite) {
        return chamar(() -> http.get().uri(api(baseUrl) + "/mudancas?depois={d}&limite={l}", depois, limite)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + chave).retrieve().body(Pagina.class));
    }

    /** Aceita a URL do backend com ou sem /api no fim. */
    static String api(String baseUrl) {
        String b = baseUrl.trim().replaceAll("/+$", "");
        return (b.endsWith("/api") ? b : b + "/api") + "/integracao/v1";
    }

    private static <T> T chamar(java.util.function.Supplier<T> s) {
        try {
            return s.get();
        } catch (HttpClientErrorException.Unauthorized | HttpClientErrorException.Forbidden e) {
            throw new IllegalArgumentException("O SysFlex recusou a chave de integração (revogada ou inválida).");
        }
    }
}
