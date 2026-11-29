import { Pause, Play, PlugZap } from 'lucide-react'
import { useState, type FormEvent } from 'react'
import { mensagemDeErro } from '@/api/client'
import type { ConectarSysflexInput, IntegracaoSysflex } from '@/api/types'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Campo } from '@/components/ui/campo'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import { Input } from '@/components/ui/input'
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table'
import { useAtivarSysflex, useConectarSysflex, useIntegracoesSysflex } from '@/hooks/queries'
import { formatDataHoraRelativa } from '@/lib/format'
import { toast } from '@/lib/toast'

const VAZIO: ConectarSysflexInput = { baseUrl: '', chave: '', adminNome: '', adminEmail: '', adminSenha: '' }

/** Sincronizou nos últimos 30 s e sem erro: está em dia (o SysAnalytics busca mudanças a cada ~5 s). */
function situacao(i: IntegracaoSysflex): { rotulo: string; variant: 'ok' | 'alerta' | 'critico' | 'neutro' } {
  if (!i.ativa) return { rotulo: 'Pausada', variant: 'neutro' }
  if (i.ultimoErro) return { rotulo: 'Com erro', variant: 'critico' }
  if (!i.ultimoSyncEm) return { rotulo: 'Aguardando primeira leitura', variant: 'alerta' }
  const segundos = (Date.now() - new Date(i.ultimoSyncEm).getTime()) / 1000
  return segundos <= 30 ? { rotulo: 'Em tempo real', variant: 'ok' } : { rotulo: 'Atrasada', variant: 'alerta' }
}

export function IntegracoesPage() {
  const { data: integracoes, isLoading, error } = useIntegracoesSysflex()
  const conectar = useConectarSysflex()
  const ativar = useAtivarSysflex()
  const [form, setForm] = useState<ConectarSysflexInput>(VAZIO)
  const campo = (k: keyof ConectarSysflexInput) => ({
    id: `sysflex-${k}`,
    value: form[k],
    onChange: (e: React.ChangeEvent<HTMLInputElement>) => setForm((f) => ({ ...f, [k]: e.target.value })),
  })

  function enviar(e: FormEvent) {
    e.preventDefault()
    conectar.mutate(form, {
      onSuccess: (r) => {
        toast.sucesso(`${r.empresaNome} conectada. Entre com ${form.adminEmail} para ver os indicadores dela.`)
        setForm(VAZIO)
      },
      onError: (erro) => toast.erro(mensagemDeErro(erro)),
    })
  }

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-2xl font-semibold tracking-tight">Integrações</h1>
        <p className="text-sm text-muted-foreground">
          Empresas do SysFlex ERP alimentando o Dashboard, o DRE, o Fluxo de caixa e o Contas a receber em tempo real
        </p>
      </div>

      <Card>
        <CardHeader>
          <CardTitle>Empresas conectadas</CardTitle>
          <CardDescription>Cada empresa do SysFlex vira uma empresa aqui, com o próprio login.</CardDescription>
        </CardHeader>
        <CardContent>
          {error ? (
            <p role="alert" className="text-sm text-destructive">{mensagemDeErro(error)}</p>
          ) : (
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>Empresa</TableHead>
                  <TableHead>Situação</TableHead>
                  <TableHead>Última leitura</TableHead>
                  <TableHead className="text-right">Mudanças aplicadas</TableHead>
                  <TableHead className="text-right">Ações</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {isLoading && (
                  <TableRow><TableCell colSpan={5} className="text-center text-muted-foreground">Carregando…</TableCell></TableRow>
                )}
                {integracoes?.length === 0 && (
                  <TableRow><TableCell colSpan={5} className="text-center text-muted-foreground">Nenhuma empresa conectada ainda</TableCell></TableRow>
                )}
                {integracoes?.map((i) => {
                  const s = situacao(i)
                  return (
                    <TableRow key={i.empresaId}>
                      <TableCell>
                        <p className="font-medium">{i.empresaNome}</p>
                        <p className="text-xs text-muted-foreground">SysFlex {i.codigoEmpresa} · {i.baseUrl}</p>
                      </TableCell>
                      <TableCell>
                        <Badge variant={s.variant}>{s.rotulo}</Badge>
                        {i.ultimoErro && <p className="mt-1 max-w-xs text-xs text-destructive">{i.ultimoErro}</p>}
                      </TableCell>
                      <TableCell className="text-sm">{i.ultimoSyncEm ? formatDataHoraRelativa(i.ultimoSyncEm) : '—'}</TableCell>
                      <TableCell className="text-right tabular-nums">{i.registrosAplicados.toLocaleString('pt-BR')}</TableCell>
                      <TableCell className="text-right">
                        <Button variant="outline" size="sm" disabled={ativar.isPending}
                          onClick={() => ativar.mutate({ empresaId: i.empresaId, ativa: !i.ativa },
                            { onError: (erro) => toast.erro(mensagemDeErro(erro)) })}>
                          {i.ativa ? <><Pause /> Pausar</> : <><Play /> Retomar</>}
                        </Button>
                      </TableCell>
                    </TableRow>
                  )
                })}
              </TableBody>
            </Table>
          )}
        </CardContent>
      </Card>

      <Card>
        <CardHeader>
          <CardTitle>Conectar empresa do SysFlex</CardTitle>
          <CardDescription>
            No SysFlex, em Usuários → Integrações, crie uma chave para o SysAnalytics e cole aqui. O histórico é trazido na
            primeira leitura; depois, cada venda, conta ou cliente que mudar lá aparece aqui em segundos.
          </CardDescription>
        </CardHeader>
        <CardContent>
          <form onSubmit={enviar} className="grid gap-4 sm:grid-cols-2">
            <Campo id="sysflex-baseUrl" rotulo="Endereço do backend do SysFlex">
              <Input {...campo('baseUrl')} placeholder="https://sismeethouse-production.up.railway.app" required />
            </Campo>
            <Campo id="sysflex-chave" rotulo="Chave de integração">
              <Input {...campo('chave')} type="password" autoComplete="off" placeholder="sfx_001_…" required />
            </Campo>
            <Campo id="sysflex-adminNome" rotulo="Nome do administrador da nova empresa">
              <Input {...campo('adminNome')} required />
            </Campo>
            <Campo id="sysflex-adminEmail" rotulo="E-mail de login dele">
              <Input {...campo('adminEmail')} type="email" required />
            </Campo>
            <Campo id="sysflex-adminSenha" rotulo="Senha inicial">
              <Input {...campo('adminSenha')} type="password" autoComplete="new-password" required />
            </Campo>
            <div className="flex items-end">
              <Button type="submit" disabled={conectar.isPending}>
                <PlugZap /> {conectar.isPending ? 'Conectando…' : 'Conectar'}
              </Button>
            </div>
          </form>
        </CardContent>
      </Card>
    </div>
  )
}
