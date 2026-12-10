// Painel de registros (administração): indicadores e gráficos dos pontos.
//
// Os dados vêm das APIs protegidas (/api/frequencia/registrar e /api/alunos)
// e ficam só na memória desta página: nada é guardado no navegador. Planilhas
// de backup adicionadas à análise são lidas pelo servidor e também não são
// gravadas em lugar nenhum.
//
// Funciona como um painel de BI: os filtros do topo valem para tudo, e clicar
// numa barra, coluna ou célula filtra o painel inteiro por ela (o gráfico de
// origem continua mostrando todas as opções, com a escolhida em destaque).
(function () {
    'use strict';

    const G = window.PainelGraficos;
    const API = {
        registros: '/api/frequencia/registrar',
        alunos: '/api/alunos',
        status: '/api/backup/status',
        planilha: '/api/painel/planilha'
    };
    // Mesmo critério do Relatório: aluno com 3 ou mais registros fica em alerta.
    const LIMITE_ALERTA = 3;
    const SERIES = [
        { chave: 'Atraso', nome: 'Atraso', plural: 'atrasos', doPlural: 'dos atrasos', classe: 'serie-atraso' },
        { chave: 'Saída Adiantada', nome: 'Saída adiantada', plural: 'saídas adiantadas', doPlural: 'das saídas adiantadas', classe: 'serie-saida' }
    ];
    const DIAS = ['Domingo', 'Segunda-feira', 'Terça-feira', 'Quarta-feira', 'Quinta-feira', 'Sexta-feira', 'Sábado'];
    const DIAS_CURTOS = ['dom', 'seg', 'ter', 'qua', 'qui', 'sex', 'sáb'];
    const DIAS_MINUSCULOS = ['domingo', 'segunda-feira', 'terça-feira', 'quarta-feira', 'quinta-feira', 'sexta-feira', 'sábado'];
    const DIAS_PLURAL = ['domingos', 'segundas-feiras', 'terças-feiras', 'quartas-feiras', 'quintas-feiras', 'sextas-feiras', 'sábados'];
    const MESES = ['janeiro', 'fevereiro', 'março', 'abril', 'maio', 'junho', 'julho', 'agosto', 'setembro', 'outubro', 'novembro', 'dezembro'];
    const MESES_CURTOS = ['jan', 'fev', 'mar', 'abr', 'mai', 'jun', 'jul', 'ago', 'set', 'out', 'nov', 'dez'];
    const DIA_MS = 86400000;
    const numero = new Intl.NumberFormat('pt-BR');
    const decimal = new Intl.NumberFormat('pt-BR', { minimumFractionDigits: 1, maximumFractionDigits: 1 });

    const $ = (seletor) => document.querySelector(seletor);
    const campos = {
        periodo: $('#filtro-periodo'),
        de: $('#filtro-de'),
        ate: $('#filtro-ate'),
        tipo: $('#filtro-tipo'),
        curso: $('#filtro-curso'),
        turma: $('#filtro-turma')
    };

    const estado = {
        nuvem: [],          // registros da nuvem (normalizados)
        alunosNuvem: [],    // alunos da nuvem (sem CPF)
        planilhas: [],      // [{ id, nome, registros, alunos }]
        status: null,       // situação do backup (retenção)
        registros: [],      // nuvem + planilhas, sem repetição
        alunos: new Map(),  // chave do aluno -> dados
        minDia: null,
        maxDia: null,
        nuvemMin: null,
        nuvemMax: null,
        horas: { de: 7, ate: 22 },
        temDomingo: false,
        falhou: false,
        carregado: false,
        periodo: '30',
        de: null,
        ate: null,
        tipo: '',
        curso: '',
        turma: '',
        cruzado: { aluno: null, data: null, diaSemana: null, hora: null },
        limiteTabela: 50,
        tabelas: new Set(), // blocos mostrados como tabela
        f: null
    };
    let contadorPlanilhas = 0;

    // ---------- Datas (dias contados desde 1970, sem fuso: a data já é a da escola) ----------

    function dois(n) {
        return String(n).padStart(2, '0');
    }

    function diaDeIso(iso) {
        const [a, m, d] = iso.split('-').map(Number);
        return Math.round(Date.UTC(a, m - 1, d) / DIA_MS);
    }

    function isoDeDia(dia) {
        return new Date(dia * DIA_MS).toISOString().slice(0, 10);
    }

    function hojeDia() {
        const iso = new Intl.DateTimeFormat('en-CA', {
            timeZone: 'America/Sao_Paulo', year: 'numeric', month: '2-digit', day: '2-digit'
        }).format(new Date());
        return diaDeIso(iso);
    }

    function partes(dia) {
        const d = new Date(dia * DIA_MS);
        return { ano: d.getUTCFullYear(), mes: d.getUTCMonth(), dia: d.getUTCDate() };
    }

    function diaDaSemana(dia) {
        return new Date(dia * DIA_MS).getUTCDay();
    }

    function inicioSemana(dia) {
        return dia - ((diaDaSemana(dia) + 6) % 7); // segunda-feira
    }

    function inicioMes(dia) {
        const p = partes(dia);
        return Math.round(Date.UTC(p.ano, p.mes, 1) / DIA_MS);
    }

    function fimMes(dia) {
        const p = partes(dia);
        return Math.round(Date.UTC(p.ano, p.mes + 1, 0) / DIA_MS);
    }

    function dataBr(dia) {
        const p = partes(dia);
        return dois(p.dia) + '/' + dois(p.mes + 1) + '/' + p.ano;
    }

    function dataCurta(dia) {
        const p = partes(dia);
        return dois(p.dia) + '/' + dois(p.mes + 1);
    }

    function faixaHora(h) {
        return dois(h) + 'h00 às ' + dois(h) + 'h59';
    }

    // ---------- Textos ----------

    function plural(n, singular, varios) {
        return numero.format(n) + ' ' + (n === 1 ? singular : varios);
    }

    function pct(parte, todo) {
        return todo > 0 ? Math.round((parte / todo) * 100) + '%' : '0%';
    }

    function maiuscula(t) {
        return t.charAt(0).toUpperCase() + t.slice(1);
    }

    // ---------- Dados ----------

    function normalizar(r, fonte) {
        const data = String(r.data || '');
        if (!/^\d{4}-\d{2}-\d{2}$/.test(data)) return null;
        const hm = /^(\d{1,2}):(\d{2})/.exec(String(r.horario || ''));
        if (!hm) return null;
        const dia = diaDeIso(data);
        const matricula = r.matricula == null ? '' : String(r.matricula).trim();
        const turma = String(r.turma || '').trim();
        const curso = String(r.curso || '').trim();
        return {
            aluno: matricula ? 'm:' + matricula : 'i:' + r.alunoId,
            matricula,
            nome: String(r.nome || '').trim() || '(sem nome)',
            turma: turma || '—',
            curso,
            tipoCurso: String(r.tipoCurso || '').trim(),
            turmaChave: turma + '|' + curso,
            tipo: /sa[ií]da|adiantad/i.test(String(r.tipo || '')) ? 'Saída Adiantada' : 'Atraso',
            data,
            dia,
            diaSemana: diaDaSemana(dia),
            horario: dois(Number(hm[1])) + ':' + hm[2],
            hora: Number(hm[1]),
            origem: /voz/i.test(String(r.origemRegistro || '')) ? 'Voz' : 'Manual',
            fonte
        };
    }

    function dadosDoAluno(a, daNuvem) {
        const matricula = a.matricula == null ? '' : String(a.matricula).trim();
        const turma = String(a.turma || '').trim();
        const curso = String(a.curso || '').trim();
        return {
            chave: matricula ? 'm:' + matricula : 'i:' + a.id,
            nome: String(a.nome || '').trim() || '(sem nome)',
            matricula,
            turma: turma || '—',
            curso,
            tipoCurso: String(a.tipoCurso || '').trim(),
            turmaChave: turma + '|' + curso,
            daNuvem,
            carteirinha: !!a.carteirinhaVinculada
        };
    }

    /** Junta nuvem e planilhas (sem repetir registros) e recalcula os extremos. */
    function juntarDados() {
        const vistos = new Set();
        const lista = [];
        const adicionar = (r) => {
            const chave = r.aluno + '|' + r.data + '|' + r.horario + '|' + r.tipo;
            if (vistos.has(chave)) return;
            vistos.add(chave);
            lista.push(r);
        };
        estado.nuvem.forEach(adicionar);
        estado.planilhas.forEach((p) => p.registros.forEach(adicionar));
        estado.registros = lista;

        const alunos = new Map();
        estado.alunosNuvem.forEach((a) => {
            const d = dadosDoAluno(a, true);
            alunos.set(d.chave, d);
        });
        estado.planilhas.forEach((p) => p.alunos.forEach((a) => {
            const d = dadosDoAluno(a, false);
            if (!alunos.has(d.chave)) alunos.set(d.chave, d);
        }));
        lista.forEach((r) => {
            if (!alunos.has(r.aluno)) {
                alunos.set(r.aluno, {
                    chave: r.aluno, nome: r.nome, matricula: r.matricula, turma: r.turma, curso: r.curso,
                    tipoCurso: r.tipoCurso, turmaChave: r.turmaChave, daNuvem: false, carteirinha: false
                });
            }
        });
        estado.alunos = alunos;

        let min = null;
        let max = null;
        let horaMin = 7;
        let horaMax = 18;
        let domingo = false;
        lista.forEach((r) => {
            if (min === null || r.dia < min) min = r.dia;
            if (max === null || r.dia > max) max = r.dia;
            horaMin = Math.min(horaMin, r.hora);
            horaMax = Math.max(horaMax, r.hora);
            if (r.diaSemana === 0) domingo = true;
        });
        estado.minDia = min;
        estado.maxDia = max;
        estado.horas = { de: horaMin, ate: horaMax };
        estado.temDomingo = domingo;
        estado.nuvemMin = estado.nuvem.reduce((m, r) => (m === null || r.dia < m ? r.dia : m), null);
        estado.nuvemMax = estado.nuvem.reduce((m, r) => (m === null || r.dia > m ? r.dia : m), null);
    }

    async function carregar() {
        const conteudo = $('#painel-conteudo');
        conteudo.classList.add('is-atualizando');
        $('#painel').setAttribute('aria-busy', 'true');
        try {
            const [rRegistros, rAlunos, rStatus] = await Promise.all([
                fetch(API.registros),
                fetch(API.alunos),
                fetch(API.status).catch(() => null)
            ]);
            if (!rRegistros.ok || !rAlunos.ok) throw new Error('falha ao carregar');
            const registros = await rRegistros.json();
            const alunos = await rAlunos.json();
            estado.nuvem = (Array.isArray(registros) ? registros : []).map((r) => normalizar(r, 'nuvem')).filter(Boolean);
            estado.alunosNuvem = Array.isArray(alunos) ? alunos : [];
            estado.status = rStatus && rStatus.ok ? await rStatus.json().catch(() => null) : null;
            estado.falhou = false;
        } catch (erro) {
            estado.falhou = true;
        }
        juntarDados();
        popularFiltros();
        conteudo.classList.remove('is-atualizando');
        $('#painel').setAttribute('aria-busy', 'false');
        estado.carregado = true;
        renderizar();
    }

    // ---------- Período e filtros ----------

    function intervalo() {
        const hoje = hojeDia();
        let r;
        switch (estado.periodo) {
            case 'hoje': r = { de: hoje, ate: hoje }; break;
            case '7': r = { de: hoje - 6, ate: hoje }; break;
            case '90': r = { de: hoje - 89, ate: hoje }; break;
            case 'mes': r = { de: inicioMes(hoje), ate: hoje }; break;
            case 'mes-anterior': {
                const fim = inicioMes(hoje) - 1;
                r = { de: inicioMes(fim), ate: fim };
                break;
            }
            case 'tudo':
                r = {
                    de: estado.minDia === null ? hoje : estado.minDia,
                    ate: Math.max(estado.maxDia === null ? hoje : estado.maxDia, hoje),
                    semComparacao: true
                };
                break;
            case 'personalizado': {
                let de = estado.de === null ? hoje - 29 : estado.de;
                let ate = estado.ate === null ? hoje : estado.ate;
                if (de > ate) [de, ate] = [ate, de];
                r = { de, ate };
                break;
            }
            default: r = { de: hoje - 29, ate: hoje };
        }
        r.dias = r.ate - r.de + 1;
        return r;
    }

    /**
     * Confere se o registro passa em todos os filtros. "ignorar" deixa de fora
     * o filtro do próprio gráfico, para ele continuar mostrando todas as opções
     * (com a escolhida em destaque), como num painel de BI.
     */
    function passa(r, f, ignorar) {
        if (r.dia < f.de || r.dia > f.ate) return false;
        if (estado.tipo && r.tipo !== estado.tipo) return false;
        if (estado.curso && r.curso !== estado.curso) return false;
        if (estado.turma && ignorar !== 'turma' && r.turmaChave !== estado.turma) return false;
        const c = estado.cruzado;
        if (c.aluno && ignorar !== 'aluno' && r.aluno !== c.aluno.chave) return false;
        if (c.data && ignorar !== 'data' && (r.dia < c.data.de || r.dia > c.data.ate)) return false;
        if (c.diaSemana !== null && ignorar !== 'diaSemana' && ignorar !== 'calor' && r.diaSemana !== c.diaSemana) return false;
        if (c.hora !== null && ignorar !== 'hora' && ignorar !== 'calor' && r.hora !== c.hora) return false;
        return true;
    }

    function filtrar(f, ignorar) {
        return estado.registros.filter((r) => passa(r, f, ignorar));
    }

    function seriesAtivas() {
        return estado.tipo ? SERIES.filter((s) => s.chave === estado.tipo) : SERIES;
    }

    function valoresVazios() {
        return seriesAtivas().map(() => 0);
    }

    function indiceSerie(tipo) {
        return seriesAtivas().findIndex((s) => s.chave === tipo);
    }

    function alunosNoEscopo() {
        return [...estado.alunos.values()].filter((a) =>
            (!estado.curso || a.curso === estado.curso) && (!estado.turma || a.turmaChave === estado.turma) &&
            (!estado.cruzado.aluno || a.chave === estado.cruzado.aluno.chave));
    }

    function rotuloTurma(chave) {
        const [turma, curso] = chave.split('|');
        return (turma || '—') + (curso ? ' · ' + curso : '');
    }

    function popularFiltros() {
        // Cursos e turmas: dos alunos cadastrados e dos registros (inclui planilhas).
        const cursos = new Set();
        const turmas = new Map(); // turmaChave -> { turma, curso }
        estado.alunos.forEach((a) => {
            if (a.curso) cursos.add(a.curso);
            turmas.set(a.turmaChave, { turma: a.turma, curso: a.curso });
        });
        estado.registros.forEach((r) => {
            if (r.curso) cursos.add(r.curso);
            if (!turmas.has(r.turmaChave)) turmas.set(r.turmaChave, { turma: r.turma, curso: r.curso });
        });
        const ordenar = (a, b) => a.localeCompare(b, 'pt-BR', { numeric: true });

        if (estado.curso && !cursos.has(estado.curso)) estado.curso = '';
        campos.curso.textContent = '';
        campos.curso.appendChild(new Option('Todos', ''));
        [...cursos].sort(ordenar).forEach((c) => campos.curso.appendChild(new Option(c, c)));
        campos.curso.value = estado.curso;

        const visiveis = [...turmas.entries()].filter(([, t]) => !estado.curso || t.curso === estado.curso);
        if (estado.turma && !visiveis.some(([chave]) => chave === estado.turma)) estado.turma = '';
        campos.turma.textContent = '';
        campos.turma.appendChild(new Option('Todas', ''));
        const porCurso = new Map();
        visiveis.forEach(([chave, t]) => {
            if (!porCurso.has(t.curso)) porCurso.set(t.curso, []);
            porCurso.get(t.curso).push([chave, t]);
        });
        [...porCurso.keys()].sort(ordenar).forEach((curso) => {
            const grupo = document.createElement('optgroup');
            grupo.label = curso || 'Sem curso';
            porCurso.get(curso).sort((a, b) => ordenar(a[1].turma, b[1].turma))
                .forEach(([chave, t]) => grupo.appendChild(new Option(t.turma, chave)));
            campos.turma.appendChild(grupo);
        });
        campos.turma.value = estado.turma;
    }

    function filtrosPadrao() {
        const c = estado.cruzado;
        return estado.periodo === '30' && !estado.tipo && !estado.curso && !estado.turma &&
            !c.aluno && !c.data && c.diaSemana === null && c.hora === null;
    }

    function limparFiltros() {
        estado.periodo = '30';
        estado.de = null;
        estado.ate = null;
        estado.tipo = '';
        estado.curso = '';
        estado.turma = '';
        estado.cruzado = { aluno: null, data: null, diaSemana: null, hora: null };
        campos.periodo.value = '30';
        campos.tipo.value = '';
        mostrarDatas();
        popularFiltros();
        aoMudarFiltro();
    }

    function aoMudarFiltro() {
        estado.limiteTabela = 50;
        renderizar();
    }

    function mostrarDatas() {
        const personalizado = estado.periodo === 'personalizado';
        $('#grupo-de').hidden = !personalizado;
        $('#grupo-ate').hidden = !personalizado;
        if (personalizado) {
            const f = intervalo();
            campos.de.value = isoDeDia(f.de);
            campos.ate.value = isoDeDia(f.ate);
        }
    }

    // ---------- Indicadores ----------

    function indicadores(lista) {
        const porAluno = new Map();
        let atrasos = 0;
        let saidas = 0;
        lista.forEach((r) => {
            if (r.tipo === 'Atraso') atrasos++;
            else saidas++;
            porAluno.set(r.aluno, (porAluno.get(r.aluno) || 0) + 1);
        });
        let alerta = 0;
        porAluno.forEach((n) => { if (n >= LIMITE_ALERTA) alerta++; });
        return { total: lista.length, atrasos, saidas, alunos: porAluno.size, alerta };
    }

    /** Mesmo filtro no período anterior de mesmo tamanho, se os dados cobrem esse período. */
    function comparacao(f) {
        if (f.semComparacao || estado.cruzado.data) return null;
        const anterior = { de: f.de - f.dias, ate: f.de - 1, dias: f.dias };
        const umDia = f.dias === 1;
        const rotulos = {
            rotulo: umDia ? 'dia anterior' : f.dias + ' dias anteriores',          // "vs. 30 dias anteriores"
            rotuloDe: umDia ? 'do dia anterior' : 'dos ' + f.dias + ' dias anteriores',
            rotuloAo: umDia ? 'ao dia anterior' : 'aos ' + f.dias + ' dias anteriores',
            rotuloNo: umDia ? 'no dia anterior' : 'nos ' + f.dias + ' dias anteriores'
        };
        if (estado.minDia === null || estado.minDia > anterior.de) {
            return Object.assign({ disponivel: false }, rotulos);
        }
        return Object.assign({ disponivel: true, ind: indicadores(filtrar(anterior)) }, rotulos);
    }

    function elemento(tag, classe, texto, pai) {
        const e = document.createElement(tag);
        if (classe) e.className = classe;
        if (texto !== undefined && texto !== null) e.textContent = texto;
        if (pai) pai.appendChild(e);
        return e;
    }

    function variacao(atual, anterior, comp) {
        const span = elemento('span', 'painel-kpi__delta');
        const diferenca = atual - anterior;
        const rotulo = comp.rotulo;
        if (diferenca === 0) {
            span.classList.add('is-igual');
            span.textContent = '= igual ' + comp.rotuloAo;
            return span;
        }
        // Mais registros é pior: subida em vermelho, queda em verde (sempre com seta e sinal).
        span.classList.add(diferenca > 0 ? 'is-pior' : 'is-melhor');
        elemento('span', null, diferenca > 0 ? '▲ ' : '▼ ', span).setAttribute('aria-hidden', 'true');
        const valor = anterior > 0
            ? (diferenca > 0 ? '+' : '−') + Math.round(Math.abs(diferenca) / anterior * 100) + '%'
            : (diferenca > 0 ? '+' : '−') + numero.format(Math.abs(diferenca));
        span.appendChild(document.createTextNode(valor + ' vs. ' + rotulo));
        elemento('span', 'sr-only', ' (antes: ' + numero.format(anterior) + ')', span);
        span.title = 'Antes: ' + numero.format(anterior) + ' · agora: ' + numero.format(atual);
        return span;
    }

    function renderizarKpis(f, lista) {
        const caixa = $('#painel-kpis');
        caixa.textContent = '';
        const atual = indicadores(lista);
        const comp = comparacao(f);
        const escopo = alunosNoEscopo().length;
        const blocos = [
            { rotulo: 'Registros', valor: atual.total, campo: 'total' },
            { rotulo: 'Atrasos', valor: atual.atrasos, campo: 'atrasos', classe: 'serie-atraso' },
            { rotulo: 'Saídas adiantadas', valor: atual.saidas, campo: 'saidas', classe: 'serie-saida' },
            {
                rotulo: 'Alunos com registro', valor: atual.alunos, campo: 'alunos',
                sub: escopo ? 'de ' + plural(escopo, 'aluno', 'alunos') + ' (' + pct(atual.alunos, escopo) + ')' : null
            },
            { rotulo: 'Alunos com 3+ registros', valor: atual.alerta, campo: 'alerta', sub: 'Mesmo alerta do Relatório' }
        ];
        blocos.forEach((b) => {
            const item = elemento('div', 'resumo-item painel-kpi', null, caixa);
            elemento('strong', null, numero.format(b.valor), item);
            const rotulo = elemento('span', 'painel-kpi__rotulo', null, item);
            if (b.classe) elemento('span', 'grafico-legenda__chave ' + b.classe, null, rotulo).setAttribute('aria-hidden', 'true');
            rotulo.appendChild(document.createTextNode(b.rotulo));
            if (b.sub) elemento('span', 'painel-kpi__sub', b.sub, item);
            if (comp && comp.disponivel) {
                item.appendChild(variacao(b.valor, comp.ind[b.campo], comp));
            } else if (comp) {
                elemento('span', 'painel-kpi__delta is-igual', 'Sem dados ' + comp.rotuloDe, item);
            }
        });
    }

    // ---------- Destaques (frases calculadas) ----------

    function contar(lista, chave) {
        const m = new Map();
        lista.forEach((r) => {
            const k = chave(r);
            m.set(k, (m.get(k) || 0) + 1);
        });
        return m;
    }

    function maior(mapa) {
        let melhor = null;
        mapa.forEach((n, k) => { if (!melhor || n > melhor[1]) melhor = [k, n]; });
        return melhor;
    }

    function renderizarDestaques(f, lista) {
        const ul = $('#painel-destaques');
        ul.textContent = '';
        const frases = [];
        if (!lista.length) {
            frases.push(estado.falhou
                ? 'Não foi possível carregar os registros. Clique em Atualizar dados para tentar de novo.'
                : 'Nenhum registro para os filtros escolhidos.');
        } else {
            seriesAtivas().forEach((s) => {
                const doTipo = lista.filter((r) => r.tipo === s.chave);
                if (doTipo.length < 2) return;
                const [hora, n] = maior(contar(doTipo, (r) => r.hora));
                frases.push(maiuscula(s.plural) + ': o horário com mais registros é das ' + faixaHora(hora) +
                    ' (' + pct(n, doTipo.length) + ' ' + s.doPlural + ').');
            });
            if (f.dias >= 7 && estado.cruzado.diaSemana === null) {
                const [dia, n] = maior(contar(lista, (r) => r.diaSemana));
                frases.push(DIAS[dia] + ' é o dia da semana com mais registros (' + pct(n, lista.length) + ').');
            }
            const porAluno = [...contar(lista, (r) => r.aluno).values()].sort((a, b) => b - a);
            if (porAluno.length >= 5) {
                const k = Math.max(1, Math.round(porAluno.length * 0.1));
                const somaTopo = porAluno.slice(0, k).reduce((t, n) => t + n, 0);
                frases.push((k === 1 ? '1 aluno' : numero.format(k) + ' alunos') + ' (10% dos que têm registro) ' +
                    (k === 1 ? 'soma ' : 'somam ') + pct(somaTopo, lista.length) + ' dos registros.');
            }
            const emAlerta = porAluno.filter((n) => n >= LIMITE_ALERTA).length;
            if (emAlerta) {
                frases.push(plural(emAlerta, 'aluno tem', 'alunos têm') + ' 3 ou mais registros no período (alerta do Relatório).');
            }
            if (!estado.turma && !estado.cruzado.aluno) {
                const porTurma = contar(lista, (r) => r.turmaChave);
                const tamanho = contar([...estado.alunos.values()], (a) => a.turmaChave);
                let melhor = null;
                porTurma.forEach((n, chave) => {
                    const alunos = tamanho.get(chave) || 0;
                    if (alunos < 3) return;
                    const taxa = n / alunos;
                    if (!melhor || taxa > melhor.taxa) melhor = { chave, taxa, alunos };
                });
                if (melhor && porTurma.size > 1) {
                    frases.push('Turma com mais registros por aluno: ' + rotuloTurma(melhor.chave) + ' (' +
                        decimal.format(melhor.taxa) + ' por aluno, ' + plural(melhor.alunos, 'aluno', 'alunos') + ').');
                }
            }
            const comp = comparacao(f);
            if (comp && comp.disponivel && comp.ind.total > 0) {
                const diferenca = lista.length - comp.ind.total;
                frases.push(diferenca === 0
                    ? 'Mesmo número de registros que ' + comp.rotuloNo + ' (' + numero.format(lista.length) + ').'
                    : 'Em relação ' + comp.rotuloAo + ', os registros ' + (diferenca > 0 ? 'subiram ' : 'caíram ') +
                        Math.round(Math.abs(diferenca) / comp.ind.total * 100) + '% (de ' + numero.format(comp.ind.total) +
                        ' para ' + numero.format(lista.length) + ').');
            }
        }
        frases.slice(0, 6).forEach((t) => elemento('li', null, t, ul));
    }

    // ---------- Blocos de gráfico ----------

    function bloco(nome) {
        const art = document.querySelector('[data-bloco="' + nome + '"]');
        return {
            art,
            grafico: art.querySelector('[data-grafico]'),
            tabela: art.querySelector('[data-tabela]'),
            acoes: art.querySelector('[data-legenda]')
        };
    }

    /** Legenda (com 2 séries) e o botão de alternar gráfico/tabela no topo do bloco. */
    function prepararBloco(nome, comLegenda) {
        const b = bloco(nome);
        b.acoes.textContent = '';
        const series = seriesAtivas();
        if (comLegenda && series.length > 1) b.acoes.appendChild(G.legenda(series));
        const botao = elemento('button', 'painel-alternar', estado.tabelas.has(nome) ? 'Ver gráfico' : 'Ver tabela', b.acoes);
        botao.type = 'button';
        botao.setAttribute('aria-pressed', String(estado.tabelas.has(nome)));
        botao.addEventListener('click', () => {
            if (estado.tabelas.has(nome)) estado.tabelas.delete(nome);
            else estado.tabelas.add(nome);
            renderizar();
            const novo = bloco(nome).acoes.querySelector('.painel-alternar');
            if (novo) novo.focus();
        });
        const emTabela = estado.tabelas.has(nome);
        b.grafico.hidden = emTabela;
        b.tabela.hidden = !emTabela;
        return b;
    }

    function vazio(container, texto) {
        container.textContent = '';
        elemento('p', 'estado-vazio', texto || 'Nenhum registro para os filtros escolhidos.', container);
    }

    function cabecalhoSeries(primeira) {
        return [{ titulo: primeira }].concat(seriesAtivas().map((s) => ({ titulo: s.nome, numerico: true })),
            seriesAtivas().length > 1 ? [{ titulo: 'Total', numerico: true }] : []);
    }

    function linhaSeries(rotulo, valores) {
        const total = valores.reduce((t, v) => t + v, 0);
        return [rotulo].concat(valores, seriesAtivas().length > 1 ? [total] : []);
    }

    function alternarCruzado(campo, valor) {
        const atual = estado.cruzado[campo];
        const igual = campo === 'aluno' || campo === 'data'
            ? atual && valor && atual.chave === valor.chave
            : atual === valor;
        estado.cruzado[campo] = igual ? null : valor;
        aoMudarFiltro();
    }

    function renderizarDias(f) {
        const granularidade = f.dias <= 62 ? 'dia' : f.dias <= 400 ? 'semana' : 'mes';
        const nomes = { dia: 'dia', semana: 'semana', mes: 'mês' };
        $('#titulo-dias').textContent = 'Registros por ' + nomes[granularidade];
        $('#ajuda-dias').textContent = dataBr(f.de) + ' a ' + dataBr(f.ate) +
            (granularidade === 'dia' ? '' : ' · agrupado por ' + nomes[granularidade] + ' por ser um período longo') +
            '. Clique numa coluna para filtrar.';
        const b = prepararBloco('dias', true);

        const grupos = [];
        const indice = new Map();
        const adicionar = (inicio, de, ate, rotulo, rotuloLongo) => {
            indice.set(inicio, grupos.length);
            grupos.push({ chave: String(inicio), de, ate, rotulo, rotuloLongo });
        };
        if (granularidade === 'dia') {
            for (let d = f.de; d <= f.ate; d++) adicionar(d, d, d, dataCurta(d), DIAS[diaDaSemana(d)] + ', ' + dataBr(d));
        } else if (granularidade === 'semana') {
            for (let s = inicioSemana(f.de); s <= f.ate; s += 7) {
                const de = Math.max(s, f.de);
                const ate = Math.min(s + 6, f.ate);
                adicionar(s, de, ate, dataCurta(de), 'Semana de ' + dataBr(de) + ' a ' + dataBr(ate));
            }
        } else {
            for (let m = inicioMes(f.de); m <= f.ate; m = fimMes(m) + 1) {
                const p = partes(m);
                adicionar(m, Math.max(m, f.de), Math.min(fimMes(m), f.ate), MESES_CURTOS[p.mes] + '/' + String(p.ano).slice(2),
                    maiuscula(MESES[p.mes]) + ' de ' + p.ano);
            }
        }
        const inicioDe = (dia) => granularidade === 'dia' ? dia : granularidade === 'semana' ? inicioSemana(dia) : inicioMes(dia);
        const valores = grupos.map(valoresVazios);
        const lista = filtrar(f, 'data');
        lista.forEach((r) => {
            const i = indice.get(inicioDe(r.dia));
            const k = indiceSerie(r.tipo);
            if (i !== undefined && k >= 0) valores[i][k]++;
        });

        const selecionada = estado.cruzado.data ? estado.cruzado.data.chave : null;
        if (!lista.length) vazio(b.grafico);
        else if (!b.grafico.hidden) {
            G.colunas(b.grafico, {
                categorias: grupos,
                series: seriesAtivas(),
                valores,
                selecionada,
                descricao: 'Registros por ' + nomes[granularidade] + ', de ' + dataBr(f.de) + ' a ' + dataBr(f.ate),
                aoSelecionar: (chave) => {
                    const g = grupos.find((x) => x.chave === chave);
                    alternarCruzado('data', {
                        chave,
                        de: g.de,
                        ate: g.ate,
                        rotulo: granularidade === 'dia' ? 'Dia: ' + DIAS_CURTOS[diaDaSemana(g.de)] + ', ' + dataBr(g.de) : g.rotuloLongo
                    });
                }
            });
        }
        G.tabela(b.tabela, cabecalhoSeries(maiuscula(nomes[granularidade])),
            grupos.map((g, i) => linhaSeries(g.rotuloLongo, valores[i])), 'Registros por ' + nomes[granularidade]);
    }

    function agruparPorAluno(lista) {
        const mapa = new Map();
        lista.forEach((r) => {
            let a = mapa.get(r.aluno);
            if (!a) {
                a = { chave: r.aluno, nome: r.nome, matricula: r.matricula, turma: r.turma, curso: r.curso, valores: valoresVazios(), total: 0 };
                mapa.set(r.aluno, a);
            }
            const k = indiceSerie(r.tipo);
            if (k >= 0) a.valores[k]++;
            a.total++;
        });
        return [...mapa.values()].sort((a, b) =>
            b.total - a.total || (b.valores[0] || 0) - (a.valores[0] || 0) || a.nome.localeCompare(b.nome, 'pt-BR'));
    }

    function renderizarAlunos(f) {
        const b = prepararBloco('alunos', true);
        const todos = agruparPorAluno(filtrar(f, 'aluno'));
        const selecionado = estado.cruzado.aluno ? estado.cruzado.aluno.chave : null;
        const topo = todos.slice(0, 10);
        if (selecionado && !topo.some((a) => a.chave === selecionado)) {
            const escolhido = todos.find((a) => a.chave === selecionado);
            if (escolhido) topo.push(escolhido);
        }
        if (!topo.length) vazio(b.grafico);
        else if (!b.grafico.hidden) {
            G.barras(b.grafico, {
                itens: topo.map((a) => ({
                    chave: a.chave,
                    rotulo: a.nome,
                    detalhe: 'Turma ' + a.turma + (a.matricula ? ' · Mat. ' + a.matricula : ''),
                    valores: a.valores,
                    notas: a.total >= LIMITE_ALERTA ? ['3 ou mais registros no período (alerta do Relatório)'] : []
                })),
                series: seriesAtivas(),
                selecionada: selecionado,
                descricao: 'Alunos com mais registros',
                aoSelecionar: (chave) => {
                    const a = topo.find((x) => x.chave === chave);
                    alternarCruzado('aluno', { chave, nome: a.nome });
                }
            });
        }
        const cab = [{ titulo: 'Aluno' }, { titulo: 'Matrícula' }, { titulo: 'Turma' }, { titulo: 'Curso' }]
            .concat(seriesAtivas().map((s) => ({ titulo: s.nome, numerico: true })), [{ titulo: 'Total', numerico: true }]);
        G.tabela(b.tabela, cab, todos.map((a) => [a.nome, a.matricula, a.turma, a.curso].concat(a.valores, [a.total])),
            'Registros por aluno');
    }

    function renderizarTurmas(f) {
        const b = prepararBloco('turmas', true);
        const tamanho = contar([...estado.alunos.values()].filter((a) => !estado.curso || a.curso === estado.curso), (a) => a.turmaChave);
        const mapa = new Map();
        filtrar(f, 'turma').forEach((r) => {
            let t = mapa.get(r.turmaChave);
            if (!t) {
                t = { chave: r.turmaChave, turma: r.turma, curso: r.curso, valores: valoresVazios(), total: 0, alunos: new Set() };
                mapa.set(r.turmaChave, t);
            }
            const k = indiceSerie(r.tipo);
            if (k >= 0) t.valores[k]++;
            t.total++;
            t.alunos.add(r.aluno);
        });
        const turmas = [...mapa.values()].sort((a, b) => b.total - a.total || a.turma.localeCompare(b.turma, 'pt-BR', { numeric: true }));
        const topo = turmas.slice(0, 12);
        if (estado.turma && !topo.some((t) => t.chave === estado.turma)) {
            const escolhida = turmas.find((t) => t.chave === estado.turma);
            if (escolhida) topo.push(escolhida);
        }
        const notas = (t) => {
            const n = tamanho.get(t.chave) || 0;
            const linhas = [plural(t.alunos.size, 'aluno com registro', 'alunos com registro') + (n ? ' de ' + numero.format(n) + ' na turma' : '')];
            if (n) linhas.push(decimal.format(t.total / n) + ' registros por aluno da turma');
            return linhas;
        };
        if (!topo.length) vazio(b.grafico);
        else if (!b.grafico.hidden) {
            G.barras(b.grafico, {
                itens: topo.map((t) => ({ chave: t.chave, rotulo: t.turma, detalhe: t.curso, valores: t.valores, notas: notas(t) })),
                series: seriesAtivas(),
                selecionada: estado.turma || null,
                descricao: 'Registros por turma',
                aoSelecionar: (chave) => {
                    estado.turma = estado.turma === chave ? '' : chave;
                    campos.turma.value = estado.turma;
                    aoMudarFiltro();
                }
            });
            if (turmas.length > topo.length) {
                elemento('p', 'painel-bloco__nota', 'Mais ' + plural(turmas.length - topo.length, 'turma', 'turmas') + ' na tabela.', b.grafico);
            }
        }
        const cab = [{ titulo: 'Turma' }, { titulo: 'Curso' }, { titulo: 'Alunos', numerico: true }, { titulo: 'Com registro', numerico: true }]
            .concat(seriesAtivas().map((s) => ({ titulo: s.nome, numerico: true })),
                [{ titulo: 'Total', numerico: true }, { titulo: 'Por aluno', numerico: true }]);
        G.tabela(b.tabela, cab, turmas.map((t) => {
            const n = tamanho.get(t.chave) || 0;
            return [t.turma, t.curso, n, t.alunos.size].concat(t.valores, [t.total, n ? decimal.format(t.total / n) : '—']);
        }), 'Registros por turma');
    }

    function horasDoEixo() {
        const horas = [];
        for (let h = estado.horas.de; h <= estado.horas.ate; h++) horas.push(h);
        return horas;
    }

    function diasDoEixo() {
        return estado.temDomingo ? [1, 2, 3, 4, 5, 6, 0] : [1, 2, 3, 4, 5, 6];
    }

    function renderizarHoras(f) {
        const b = prepararBloco('horas', true);
        const horas = horasDoEixo();
        const valores = horas.map(valoresVazios);
        const lista = filtrar(f, 'hora');
        lista.forEach((r) => {
            const i = horas.indexOf(r.hora);
            const k = indiceSerie(r.tipo);
            if (i >= 0 && k >= 0) valores[i][k]++;
        });
        const categorias = horas.map((h) => ({ chave: h, rotulo: h + 'h', rotuloLongo: 'Das ' + faixaHora(h) }));
        if (!lista.length) vazio(b.grafico);
        else if (!b.grafico.hidden) {
            G.colunas(b.grafico, {
                categorias,
                series: seriesAtivas(),
                valores,
                selecionada: estado.cruzado.hora,
                descricao: 'Registros por hora do dia',
                aoSelecionar: (h) => alternarCruzado('hora', h)
            });
        }
        G.tabela(b.tabela, cabecalhoSeries('Hora'), categorias.map((c, i) => linhaSeries(c.rotuloLongo, valores[i])),
            'Registros por hora do dia');
    }

    /** Quantas vezes cada dia da semana aparece no período (para a média por dia). */
    function ocorrencias(f) {
        const n = [0, 0, 0, 0, 0, 0, 0];
        for (let d = f.de; d <= f.ate; d++) n[diaDaSemana(d)]++;
        return n;
    }

    function renderizarSemana(f) {
        const b = prepararBloco('semana', true);
        const dias = diasDoEixo();
        const valores = dias.map(valoresVazios);
        const lista = filtrar(f, 'diaSemana');
        lista.forEach((r) => {
            const i = dias.indexOf(r.diaSemana);
            const k = indiceSerie(r.tipo);
            if (i >= 0 && k >= 0) valores[i][k]++;
        });
        const vezes = ocorrencias(estado.cruzado.data ? { de: estado.cruzado.data.de, ate: estado.cruzado.data.ate } : f);
        const categorias = dias.map((d) => ({ chave: d, rotulo: DIAS_CURTOS[d], rotuloLongo: DIAS[d] }));
        const media = (i) => {
            const total = valores[i].reduce((t, v) => t + v, 0);
            const n = vezes[dias[i]];
            return n ? decimal.format(total / n) : '—';
        };
        if (!lista.length) vazio(b.grafico);
        else if (!b.grafico.hidden) {
            G.colunas(b.grafico, {
                categorias,
                series: seriesAtivas(),
                valores,
                selecionada: estado.cruzado.diaSemana,
                descricao: 'Registros por dia da semana',
                aoSelecionar: (d) => alternarCruzado('diaSemana', d),
                notas: (i) => [plural(vezes[dias[i]], DIAS_MINUSCULOS[dias[i]], DIAS_PLURAL[dias[i]]) + ' no período · média de ' +
                    media(i) + ' por dia']
            });
        }
        G.tabela(b.tabela, cabecalhoSeries('Dia da semana').concat([{ titulo: 'Média por dia', numerico: true }]),
            categorias.map((c, i) => linhaSeries(c.rotuloLongo, valores[i]).concat([media(i)])), 'Registros por dia da semana');
    }

    function renderizarCalor(f) {
        const b = prepararBloco('calor', false);
        const dias = diasDoEixo();
        const horas = horasDoEixo();
        const valores = dias.map(() => horas.map(() => 0));
        const porTipo = dias.map(() => horas.map(valoresVazios));
        const lista = filtrar(f, 'calor');
        lista.forEach((r) => {
            const li = dias.indexOf(r.diaSemana);
            const ci = horas.indexOf(r.hora);
            const k = indiceSerie(r.tipo);
            if (li < 0 || ci < 0 || k < 0) return;
            valores[li][ci]++;
            porTipo[li][ci][k]++;
        });
        if (!lista.length) vazio(b.grafico);
        else if (!b.grafico.hidden) {
            G.calor(b.grafico, {
                linhas: dias.map((d) => ({ chave: d, rotulo: DIAS_CURTOS[d] })),
                colunas: horas.map((h) => ({ chave: h, rotulo: h + 'h' })),
                valores,
                selecionada: { linha: estado.cruzado.diaSemana, coluna: estado.cruzado.hora },
                descricao: 'Registros por dia da semana e hora',
                dica: (li, ci) => ({
                    titulo: DIAS[dias[li]] + ', das ' + faixaHora(horas[ci]),
                    linhas: seriesAtivas().map((s, k) => ({ classe: s.classe, valor: numero.format(porTipo[li][ci][k]), nome: s.nome }))
                        .concat(seriesAtivas().length > 1 ? [{ valor: numero.format(valores[li][ci]), nome: 'total' }] : [])
                }),
                aoSelecionar: (d, h) => {
                    const c = estado.cruzado;
                    if (c.diaSemana === d && c.hora === h) {
                        c.diaSemana = null;
                        c.hora = null;
                    } else {
                        c.diaSemana = d;
                        c.hora = h;
                    }
                    aoMudarFiltro();
                }
            });
        }
        G.tabela(b.tabela, [{ titulo: 'Dia' }].concat(horas.map((h) => ({ titulo: h + 'h', numerico: true }))),
            dias.map((d, li) => [DIAS[d]].concat(valores[li])), 'Registros por dia da semana e hora');
    }

    function renderizarUso(f, lista) {
        const b = prepararBloco('uso', false);
        const voz = lista.filter((r) => r.origem === 'Voz').length;
        const naNuvem = alunosNoEscopo().filter((a) => a.daNuvem);
        const vinculadas = naNuvem.filter((a) => a.carteirinha).length;
        const itens = [
            {
                rotulo: 'Registrados pela tela',
                valor: lista.length - voz,
                total: lista.length,
                detalhe: lista.length ? plural(lista.length - voz, 'registro', 'registros') + ' de ' + numero.format(lista.length) : 'Sem registros no período'
            },
            {
                rotulo: 'Pelo modo de voz (acessibilidade)',
                valor: voz,
                total: lista.length,
                detalhe: lista.length ? plural(voz, 'registro', 'registros') + ' de ' + numero.format(lista.length) : 'Sem registros no período'
            },
            {
                rotulo: 'Alunos com carteirinha vinculada (QR Code)',
                valor: vinculadas,
                total: naNuvem.length,
                detalhe: plural(vinculadas, 'aluno', 'alunos') + ' de ' + numero.format(naNuvem.length) + ' cadastrados hoje'
            }
        ];
        if (!b.grafico.hidden) G.medidores(b.grafico, itens);
        G.tabela(b.tabela, [{ titulo: 'Indicador' }, { titulo: 'Quantidade', numerico: true }, { titulo: 'De', numerico: true }, { titulo: '%', numerico: true }],
            itens.map((it) => [it.rotulo, it.valor, it.total, pct(it.valor, it.total)]), 'Como os registros foram feitos');
    }

    // ---------- Tabela de registros ----------

    function ordenarRegistros(lista) {
        return lista.slice().sort((a, b) => b.dia - a.dia || b.horario.localeCompare(a.horario) || a.nome.localeCompare(b.nome, 'pt-BR'));
    }

    function renderizarRegistros(lista) {
        const tbody = $('#lista-registros');
        tbody.textContent = '';
        const ordenados = ordenarRegistros(lista);
        const mostrados = ordenados.slice(0, estado.limiteTabela);
        mostrados.forEach((r) => {
            const tr = elemento('tr', null, null, tbody);
            [dataBr(r.dia), r.horario, r.nome, r.matricula, r.turma, r.curso, r.tipo, r.origem === 'Voz' ? 'Voz' : 'Tela']
                .forEach((v) => elemento('td', null, v, tr));
        });
        $('#registros-vazio').hidden = ordenados.length > 0;
        $('#contagem-registros').textContent = ordenados.length
            ? 'Mostrando ' + numero.format(mostrados.length) + ' de ' + plural(ordenados.length, 'registro', 'registros') + ', do mais recente ao mais antigo.'
            : '';
        const mais = $('#btn-mais-registros');
        mais.hidden = ordenados.length <= mostrados.length;
        mais.textContent = 'Mostrar mais ' + Math.min(50, ordenados.length - mostrados.length) + ' registros';
    }

    // ---------- Fonte dos dados, chips e planilhas ----------

    function renderizarFonte() {
        const p = $('#painel-fonte');
        if (estado.falhou) {
            p.textContent = 'Não foi possível carregar os registros da nuvem. Verifique a conexão e clique em Atualizar dados.';
            return;
        }
        const partesTexto = ['Nuvem: ' + plural(estado.nuvem.length, 'registro', 'registros') +
            (estado.nuvemMin !== null ? ' (de ' + dataBr(estado.nuvemMin) + ' a ' + dataBr(estado.nuvemMax) + ')' : '') + '.'];
        if (estado.planilhas.length) {
            const n = estado.planilhas.reduce((t, x) => t + x.registros.length, 0);
            partesTexto.push('Planilhas de backup: ' + plural(n, 'registro', 'registros') +
                (estado.minDia !== null ? '; análise de ' + dataBr(estado.minDia) + ' a ' + dataBr(estado.maxDia) : '') + '.');
        }
        if (estado.status && estado.status.automaticoAtivo) {
            partesTexto.push('O backup automático tira da nuvem os registros com mais de ' + plural(estado.status.retencaoDias, 'dia', 'dias') +
                '; para ver períodos anteriores, adicione as planilhas de backup.');
        }
        p.textContent = partesTexto.join(' ');
    }

    function renderizarChips() {
        const caixa = $('#painel-chips');
        caixa.textContent = '';
        const c = estado.cruzado;
        const chips = [];
        if (c.aluno) chips.push(['Aluno: ' + c.aluno.nome, () => { c.aluno = null; }]);
        if (c.data) chips.push([c.data.rotulo, () => { c.data = null; }]);
        if (c.diaSemana !== null) chips.push(['Dia da semana: ' + DIAS[c.diaSemana], () => { c.diaSemana = null; }]);
        if (c.hora !== null) chips.push(['Hora: ' + faixaHora(c.hora), () => { c.hora = null; }]);
        if (estado.turma) chips.push(['Turma: ' + rotuloTurma(estado.turma), () => { estado.turma = ''; campos.turma.value = ''; }]);
        chips.forEach(([rotulo, limpar]) => {
            const botao = elemento('button', 'painel-chip', null, caixa);
            botao.type = 'button';
            elemento('span', null, rotulo, botao);
            elemento('span', 'painel-chip__x', '×', botao).setAttribute('aria-hidden', 'true');
            botao.setAttribute('aria-label', 'Remover filtro ' + rotulo);
            botao.addEventListener('click', () => {
                limpar();
                aoMudarFiltro();
                const proximo = $('#painel-chips button');
                (proximo || campos.periodo).focus();
            });
        });
        if (!filtrosPadrao()) {
            const limpar = elemento('button', 'btn-como-link painel-limpar', 'Limpar filtros', caixa);
            limpar.type = 'button';
            limpar.addEventListener('click', () => {
                limparFiltros();
                campos.periodo.focus();
            });
        }
    }

    function renderizarPlanilhas() {
        const ul = $('#lista-planilhas');
        ul.textContent = '';
        estado.planilhas.forEach((p) => {
            const li = elemento('li', null, null, ul);
            const botao = elemento('button', 'painel-chip painel-chip--planilha', null, li);
            botao.type = 'button';
            elemento('span', null, p.nome + ' · ' + plural(p.registros.length, 'registro', 'registros'), botao);
            elemento('span', 'painel-chip__x', '×', botao).setAttribute('aria-hidden', 'true');
            botao.setAttribute('aria-label', 'Tirar da análise a planilha ' + p.nome);
            botao.addEventListener('click', () => {
                estado.planilhas = estado.planilhas.filter((x) => x.id !== p.id);
                juntarDados();
                popularFiltros();
                aoMudarFiltro();
            });
        });
    }

    function avisoPlanilha(texto, tipo) {
        const p = $('#planilha-feedback');
        p.textContent = texto;
        p.className = 'feedback feedback--' + (tipo || 'sucesso');
        p.hidden = !texto;
    }

    async function adicionarPlanilha(evento) {
        evento.preventDefault();
        const entrada = $('#planilha-arquivo');
        const senha = $('#planilha-senha');
        const arquivo = entrada.files && entrada.files[0];
        if (!arquivo) {
            avisoPlanilha('Escolha a planilha de backup (.xlsx).', 'erro-validacao');
            return;
        }
        const dados = new FormData();
        dados.append('file', arquivo);
        if (senha.value) dados.append('senha', senha.value);
        const botao = $('#btn-planilha');
        botao.disabled = true;
        avisoPlanilha('Lendo a planilha...', 'sucesso');
        try {
            const resposta = await fetch(API.planilha, { method: 'POST', body: dados });
            const corpo = await resposta.json().catch(() => ({}));
            if (!resposta.ok) {
                avisoPlanilha(corpo.mensagem || 'Não foi possível ler a planilha.', 'erro-validacao');
                return;
            }
            const registros = (corpo.registros || []).map((r) => normalizar(r, 'planilha')).filter(Boolean);
            estado.planilhas.push({
                id: ++contadorPlanilhas,
                nome: corpo.arquivo || arquivo.name,
                registros,
                alunos: Array.isArray(corpo.alunos) ? corpo.alunos : []
            });
            entrada.value = '';
            juntarDados();
            popularFiltros();
            let texto = arquivo.name + ': ' + plural(registros.length, 'registro adicionado', 'registros adicionados') + ' à análise.';
            // Registros antigos ficam fora dos períodos recentes: mostra o período todo.
            const f = intervalo();
            if (registros.length && registros.every((r) => r.dia < f.de || r.dia > f.ate)) {
                estado.periodo = 'tudo';
                campos.periodo.value = 'tudo';
                mostrarDatas();
                texto += ' O período mudou para "Todo o período" para mostrá-los.';
            }
            avisoPlanilha(texto, 'sucesso');
            aoMudarFiltro();
        } catch (erro) {
            avisoPlanilha('Não foi possível enviar a planilha. Verifique a conexão.', 'erro-rede');
        } finally {
            senha.value = '';
            botao.disabled = false;
        }
    }

    // ---------- Exportação ----------

    function celulaCsv(valor) {
        let t = String(valor === null || valor === undefined ? '' : valor);
        if (/^[=+\-@\t\r]/.test(t)) t = "'" + t; // não vira fórmula ao abrir no Excel
        return /[;"\r\n]/.test(t) ? '"' + t.replace(/"/g, '""') + '"' : t;
    }

    function exportarCsv() {
        const f = estado.f || intervalo();
        const lista = ordenarRegistros(filtrar(f));
        const linhas = [['Data', 'Horário', 'Aluno', 'Matrícula', 'Turma', 'Curso', 'Tipo de curso', 'Tipo', 'Origem']]
            .concat(lista.map((r) => [dataBr(r.dia), r.horario, r.nome, r.matricula, r.turma, r.curso, r.tipoCurso, r.tipo,
                r.origem === 'Voz' ? 'Voz' : 'Tela']));
        const csv = '﻿' + linhas.map((l) => l.map(celulaCsv).join(';')).join('\r\n');
        const url = URL.createObjectURL(new Blob([csv], { type: 'text/csv;charset=utf-8' }));
        const link = document.createElement('a');
        link.href = url;
        link.download = 'registros-' + isoDeDia(f.de) + '-a-' + isoDeDia(f.ate) + '.csv';
        document.body.appendChild(link);
        link.click();
        link.remove();
        setTimeout(() => URL.revokeObjectURL(url), 2000);
    }

    // ---------- Desenho ----------

    function renderizar() {
        G.esconderDica();
        const f = intervalo();
        estado.f = f;
        const lista = filtrar(f);
        renderizarFonte();
        renderizarPlanilhas();
        renderizarChips();
        renderizarKpis(f, lista);
        renderizarDestaques(f, lista);
        renderizarDias(f);
        renderizarAlunos(f);
        renderizarTurmas(f);
        renderizarHoras(f);
        renderizarSemana(f);
        renderizarCalor(f);
        renderizarUso(f, lista);
        renderizarRegistros(lista);
    }

    // ---------- Eventos ----------

    campos.periodo.addEventListener('change', () => {
        estado.periodo = campos.periodo.value;
        estado.cruzado.data = null;
        if (estado.periodo === 'personalizado') {
            const atual = estado.f || intervalo();
            estado.de = atual.de;
            estado.ate = atual.ate;
        }
        mostrarDatas();
        aoMudarFiltro();
    });
    campos.de.addEventListener('change', () => {
        if (!campos.de.value) return;
        estado.de = diaDeIso(campos.de.value);
        estado.cruzado.data = null;
        aoMudarFiltro();
    });
    campos.ate.addEventListener('change', () => {
        if (!campos.ate.value) return;
        estado.ate = diaDeIso(campos.ate.value);
        estado.cruzado.data = null;
        aoMudarFiltro();
    });
    campos.tipo.addEventListener('change', () => {
        estado.tipo = campos.tipo.value;
        aoMudarFiltro();
    });
    campos.curso.addEventListener('change', () => {
        estado.curso = campos.curso.value;
        popularFiltros();
        aoMudarFiltro();
    });
    campos.turma.addEventListener('change', () => {
        estado.turma = campos.turma.value;
        aoMudarFiltro();
    });
    $('#painel-filtros').addEventListener('submit', (e) => e.preventDefault());
    $('#btn-atualizar').addEventListener('click', carregar);
    $('#btn-exportar').addEventListener('click', exportarCsv);
    $('#btn-mais-registros').addEventListener('click', () => {
        estado.limiteTabela += 50;
        renderizarRegistros(filtrar(estado.f || intervalo()));
    });
    $('#form-planilha').addEventListener('submit', adicionarPlanilha);

    // Redesenha os gráficos quando a largura muda (janela, zoom).
    let larguraAnterior = 0;
    let espera = null;
    new ResizeObserver((entradas) => {
        const largura = Math.round(entradas[0].contentRect.width);
        if (!estado.carregado || Math.abs(largura - larguraAnterior) < 8) return;
        larguraAnterior = largura;
        clearTimeout(espera);
        espera = setTimeout(renderizar, 120);
    }).observe($('#painel-conteudo'));

    carregar();
})();
