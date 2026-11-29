package com.sysanalytics.crm.integracao;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/integracoes/sysflex")
@Tag(name = "Integração SysFlex")
public class IntegracaoSysflexController {

    private final IntegracaoSysflexService service;

    public IntegracaoSysflexController(IntegracaoSysflexService service) {
        this.service = service;
    }

    @GetMapping
    @Operation(summary = "Empresas do SysFlex conectadas e a situação da sincronização")
    public List<IntegracaoSysflexService.Situacao> listar() {
        return service.listar();
    }

    @PostMapping
    @Operation(summary = "Conecta uma empresa do SysFlex pela chave de integração (cria a empresa aqui)")
    public IntegracaoSysflexService.Situacao conectar(@RequestBody IntegracaoSysflexService.Conectar dto) {
        return service.conectar(dto);
    }

    public record Ativa(boolean ativa) {}

    @PatchMapping("/{empresaId}")
    @Operation(summary = "Pausa ou retoma a sincronização")
    public ResponseEntity<Void> ativar(@PathVariable long empresaId, @RequestBody Ativa dto) {
        service.ativar(empresaId, dto.ativa());
        return ResponseEntity.noContent().build();
    }
}
