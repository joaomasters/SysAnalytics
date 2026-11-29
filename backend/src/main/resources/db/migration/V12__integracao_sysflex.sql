-- Integração com o SysFlex ERP: cada empresa do SysFlex vira uma empresa aqui, alimentada pelo feed de
-- alterações do SysFlex (GET /integracao/v1/mudancas). As colunas sysflex_* ligam cada registro ao original,
-- para regravar sem duplicar quando ele muda lá (venda cancelada, conta paga, cliente editado).

CREATE TABLE integracao_sysflex (
    empresa_id               BIGINT       PRIMARY KEY REFERENCES empresa (id),
    base_url                 VARCHAR(300) NOT NULL,
    codigo_empresa           VARCHAR(20)  NOT NULL,
    chave_cifrada            TEXT         NOT NULL,
    cursor_mudancas          BIGINT       NOT NULL DEFAULT 0,
    ativa                    BOOLEAN      NOT NULL DEFAULT TRUE,
    conectada_por_empresa_id BIGINT       REFERENCES empresa (id),
    usuario_sistema_id       BIGINT       NOT NULL REFERENCES usuario (id),
    vendedor_padrao_id       BIGINT       NOT NULL REFERENCES vendedor (id),
    cliente_consumidor_id    BIGINT       NOT NULL REFERENCES cliente (id),
    registros_aplicados      BIGINT       NOT NULL DEFAULT 0,
    ultimo_sync_em           TIMESTAMPTZ,
    ultima_mudanca_em        TIMESTAMPTZ,
    ultimo_erro              VARCHAR(500),
    criada_em                TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uk_integracao_sysflex_origem UNIQUE (base_url, codigo_empresa)
);

ALTER TABLE vendedor      ADD COLUMN sysflex_id BIGINT;
ALTER TABLE cliente       ADD COLUMN sysflex_id BIGINT;
ALTER TABLE faturamento   ADD COLUMN sysflex_id BIGINT;
ALTER TABLE titulo_receber ADD COLUMN sysflex_id BIGINT;
ALTER TABLE baixa_receber ADD COLUMN sysflex_id BIGINT;
ALTER TABLE fornecedor    ADD COLUMN sysflex_chave VARCHAR(160);
ALTER TABLE conta_pagar   ADD COLUMN sysflex_id BIGINT;
ALTER TABLE baixa_pagar   ADD COLUMN sysflex_id BIGINT;
ALTER TABLE custo         ADD COLUMN sysflex_conta_id BIGINT;

CREATE UNIQUE INDEX uk_vendedor_sysflex       ON vendedor (empresa_id, sysflex_id)       WHERE sysflex_id IS NOT NULL;
CREATE UNIQUE INDEX uk_cliente_sysflex        ON cliente (empresa_id, sysflex_id)        WHERE sysflex_id IS NOT NULL;
CREATE UNIQUE INDEX uk_faturamento_sysflex    ON faturamento (empresa_id, sysflex_id)    WHERE sysflex_id IS NOT NULL;
CREATE UNIQUE INDEX uk_titulo_receber_sysflex ON titulo_receber (empresa_id, sysflex_id) WHERE sysflex_id IS NOT NULL;
CREATE UNIQUE INDEX uk_fornecedor_sysflex     ON fornecedor (empresa_id, sysflex_chave)  WHERE sysflex_chave IS NOT NULL;
CREATE UNIQUE INDEX uk_conta_pagar_sysflex    ON conta_pagar (empresa_id, sysflex_id)    WHERE sysflex_id IS NOT NULL;
CREATE INDEX idx_custo_sysflex                ON custo (empresa_id, sysflex_conta_id)    WHERE sysflex_conta_id IS NOT NULL;
