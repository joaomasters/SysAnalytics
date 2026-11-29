package com.sysanalytics.crm.seed;

import com.sysanalytics.crm.security.PoliticaSenha;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;

/**
 * Primeiro acesso em produção, onde o seed de demonstração fica desligado: sem nenhum usuário no banco e com
 * CRM_ADMIN_INICIAL_EMAIL / CRM_ADMIN_INICIAL_SENHA definidos, cria a empresa "SysAnalytics (administração)" e
 * esse ADMIN, com senha temporária (troca obrigatória no primeiro login). É dali que se conectam as empresas
 * do SysFlex. Com usuários já cadastrados, não faz nada: as variáveis podem até ser apagadas depois.
 */
@Component
@Order(0)
public class AdminInicial implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminInicial.class);

    private final JdbcTemplate jdbc;
    private final PasswordEncoder senhas;
    private final String email;
    private final String senha;

    public AdminInicial(JdbcTemplate jdbc, PasswordEncoder senhas,
                        @Value("${crm.admin-inicial.email:}") String email,
                        @Value("${crm.admin-inicial.senha:}") String senha) {
        this.jdbc = jdbc;
        this.senhas = senhas;
        this.email = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
        this.senha = senha == null ? "" : senha;
    }

    @Override
    @Transactional
    public void run(String... args) {
        if (email.isBlank() || senha.isBlank()) return;
        Integer usuarios = jdbc.queryForObject("SELECT COUNT(*) FROM usuario", Integer.class);
        if (usuarios != null && usuarios > 0) return;
        PoliticaSenha.validar(senha, email, "Administrador");
        Long empresa = jdbc.queryForObject(
                "INSERT INTO empresa (nome, cnpj) VALUES ('SysAnalytics (administração)', 'ADMINISTRACAO') RETURNING id", Long.class);
        jdbc.update("INSERT INTO usuario (empresa_id, nome, email, senha_hash, perfil, ativo, senha_temporaria)"
                + " VALUES (?, 'Administrador', ?, ?, 'ADMIN', TRUE, TRUE)", empresa, email, senhas.encode(senha));
        log.info("Administrador inicial criado ({}). A senha precisa ser trocada no primeiro acesso.", email);
    }
}
