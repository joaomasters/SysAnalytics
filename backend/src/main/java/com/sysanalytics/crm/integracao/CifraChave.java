package com.sysanalytics.crm.integracao;

import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Cifra a chave de API do SysFlex no banco (AES-256-GCM). O segredo vem de CRM_INTEGRACAO_SEGREDO; sem ele,
 * a chave ficaria legível para quem lê o banco.
 */
@Component
public class CifraChave {

    private static final SecureRandom RANDOM = new SecureRandom();
    private final SecretKeySpec chave;

    public CifraChave(@Value("${crm.integracao.segredo}") String segredo) {
        if (segredo == null || segredo.length() < 32) {
            throw new IllegalStateException("crm.integracao.segredo precisa ter ao menos 32 caracteres");
        }
        if (segredo.startsWith("dev-only")) {
            LoggerFactory.getLogger(CifraChave.class).warn(
                    "ATENÇÃO: usando o CRM_INTEGRACAO_SEGREDO padrão de desenvolvimento. Defina a variável antes de ir para produção.");
        }
        try {
            this.chave = new SecretKeySpec(MessageDigest.getInstance("SHA-256").digest(segredo.getBytes(StandardCharsets.UTF_8)), "AES");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public String cifrar(String texto) {
        try {
            byte[] iv = new byte[12];
            RANDOM.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, chave, new GCMParameterSpec(128, iv));
            byte[] cifrado = c.doFinal(texto.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(ByteBuffer.allocate(iv.length + cifrado.length).put(iv).put(cifrado).array());
        } catch (Exception e) {
            throw new IllegalStateException("Falha ao cifrar a chave de integração", e);
        }
    }

    public String decifrar(String base64) {
        try {
            byte[] tudo = Base64.getDecoder().decode(base64);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, chave, new GCMParameterSpec(128, tudo, 0, 12));
            return new String(c.doFinal(tudo, 12, tudo.length - 12), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("Não foi possível decifrar a chave de integração (o CRM_INTEGRACAO_SEGREDO mudou?)", e);
        }
    }
}
