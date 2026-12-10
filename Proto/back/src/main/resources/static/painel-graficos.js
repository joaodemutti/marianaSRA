/*
 * Gráficos do painel (SVG e HTML puros, sem biblioteca externa).
 *
 * Regras seguidas por todos os componentes:
 * - marcas finas (colunas e barras com no máximo 24px), ponta arredondada de
 *   4px do lado do dado e reta na linha de base; 2px de espaço entre segmentos;
 * - grade e eixos em linhas finas e claras; texto nunca na cor da série (a cor
 *   fica na marca ao lado do texto);
 * - dica ao passar o mouse e ao focar pelo teclado, com o valor em destaque;
 *   tudo também aparece na visão em tabela de cada gráfico;
 * - clicar (ou Enter/Espaço) numa marca filtra o painel inteiro por ela;
 * - nomes vindos dos dados entram sempre com textContent, nunca innerHTML.
 *
 * Cores das séries e da escala ficam no CSS (classes .serie-*), validadas
 * para daltonismo e contraste.
 */
(function (global) {
    'use strict';

    var NS = 'http://www.w3.org/2000/svg';
    var numero = new Intl.NumberFormat('pt-BR');

    // Escala sequencial (uma cor, do claro ao escuro) do mapa de calor e dos medidores.
    var RAMPA = ['#cce3fd', '#9dc8f7', '#6aabf1', '#338ced', '#2370cd', '#1757ac', '#0e3d7e'];

    // ---------- Auxiliares ----------

    function svg(tag, atributos, pai) {
        var e = document.createElementNS(NS, tag);
        Object.keys(atributos || {}).forEach(function (k) {
            if (atributos[k] !== null && atributos[k] !== undefined) e.setAttribute(k, atributos[k]);
        });
        if (pai) pai.appendChild(e);
        return e;
    }

    function el(tag, classe, texto, pai) {
        var e = document.createElement(tag);
        if (classe) e.className = classe;
        if (texto !== null && texto !== undefined) e.textContent = texto;
        if (pai) pai.appendChild(e);
        return e;
    }

    function soma(lista) {
        var t = 0;
        for (var i = 0; i < lista.length; i++) t += lista[i] || 0;
        return t;
    }

    function limitar(v, min, max) {
        return Math.max(min, Math.min(max, v));
    }

    /** Escala "redonda" para o eixo: passo 1, 2 ou 5 × 10^n (contagens: passo mínimo 1). */
    function escalaRedonda(maximo, marcas) {
        if (!(maximo > 0)) return { maximo: marcas, passo: 1 };
        var bruto = maximo / marcas;
        var potencia = Math.pow(10, Math.floor(Math.log10(bruto)));
        var passo = [1, 2, 5, 10].map(function (m) { return m * potencia; })
            .filter(function (p) { return p >= bruto; })[0];
        passo = Math.max(1, passo);
        return { maximo: Math.ceil(maximo / passo) * passo, passo: passo };
    }

    /** Chave do item com foco dentro do contêiner (para devolver o foco depois de redesenhar). */
    function chaveFocada(container) {
        var ativo = document.activeElement;
        return ativo && container.contains(ativo) ? ativo.getAttribute('data-chave') : null;
    }

    function devolverFoco(container, chave) {
        if (chave === null) return;
        var alvos = container.querySelectorAll('[data-chave]');
        for (var i = 0; i < alvos.length; i++) {
            if (alvos[i].getAttribute('data-chave') === chave) {
                alvos[i].focus({ preventScroll: true });
                return;
            }
        }
    }

    /**
     * Foco "itinerante": um único item do gráfico entra na ordem do Tab; as
     * setas andam entre os itens (em grade, quando há colunas), Home/End vão
     * às pontas e Enter/Espaço ativam.
     */
    function focoItinerante(itens, opcoes) {
        if (!itens.length) return;
        var inicial = limitar(opcoes.inicial || 0, 0, itens.length - 1);
        itens.forEach(function (item, i) {
            item.setAttribute('tabindex', i === inicial ? '0' : '-1');
            item.addEventListener('keydown', function (e) {
                var colunas = opcoes.colunas || 0;
                var j;
                switch (e.key) {
                    case 'ArrowRight': j = i + 1; break;
                    case 'ArrowLeft': j = i - 1; break;
                    case 'ArrowDown': j = colunas ? i + colunas : i + 1; break;
                    case 'ArrowUp': j = colunas ? i - colunas : i - 1; break;
                    case 'Home': j = 0; break;
                    case 'End': j = itens.length - 1; break;
                    case 'Enter':
                    case ' ':
                        e.preventDefault();
                        if (opcoes.aoAtivar) opcoes.aoAtivar(i);
                        return;
                    default:
                        return;
                }
                e.preventDefault();
                if (j < 0 || j >= itens.length) return;
                item.setAttribute('tabindex', '-1');
                itens[j].setAttribute('tabindex', '0');
                itens[j].focus();
            });
        });
    }

    // ---------- Dica (tooltip) ----------

    var dicaEl = null;
    var donoDica = null; // elemento que abriu a dica (um blur atrasado de outro não a fecha)
    var dicaDoFoco = false; // aberta pelo teclado: acompanha o elemento quando a página rola
    // Logo depois de uma tecla, o navegador gera eventos de ponteiro sozinho (o
    // conteúdo mudou debaixo do mouse parado); eles não devem roubar a dica do foco.
    var ultimaTecla = 0;
    document.addEventListener('keydown', function () { ultimaTecla = Date.now(); }, true);
    function ponteiroDeVerdade() {
        return Date.now() - ultimaTecla > 600;
    }

    function caixaDica() {
        if (!dicaEl) {
            dicaEl = el('div', 'grafico-dica', null, document.body);
            dicaEl.setAttribute('role', 'tooltip');
            dicaEl.hidden = true;
            global.addEventListener('scroll', function () {
                if (dicaDoFoco && donoDica && donoDica.isConnected) posicionarDica({ rect: donoDica.getBoundingClientRect() });
                else esconderDica();
            }, { passive: true });
        }
        return dicaEl;
    }

    /**
     * conteudo: { titulo, linhas: [{ classe, valor, nome }], notas: [texto] }
     * posicao: { x, y } do ponteiro ou { rect } do elemento focado.
     */
    function mostrarDica(conteudo, posicao) {
        var d = caixaDica();
        d.textContent = '';
        el('div', 'grafico-dica__titulo', conteudo.titulo, d);
        (conteudo.linhas || []).forEach(function (l) {
            var linha = el('div', 'grafico-dica__linha', null, d);
            el('span', 'grafico-dica__chave ' + (l.classe || 'grafico-dica__chave--neutra'), null, linha);
            el('strong', 'grafico-dica__valor', l.valor, linha);
            el('span', 'grafico-dica__nome', l.nome, linha);
        });
        (conteudo.notas || []).forEach(function (n) { el('div', 'grafico-dica__nota', n, d); });
        d.hidden = false;
        posicionarDica(posicao);
    }

    function posicionarDica(p) {
        if (!dicaEl || dicaEl.hidden) return;
        var r = dicaEl.getBoundingClientRect();
        var largura = document.documentElement.clientWidth;
        var altura = document.documentElement.clientHeight;
        var x;
        var y;
        if (p.rect) {
            x = p.rect.left + p.rect.width / 2 - r.width / 2;
            y = p.rect.top - r.height - 10;
            if (y < 8) y = p.rect.bottom + 10;
        } else {
            x = p.x + 14;
            y = p.y + 16;
            if (x + r.width > largura - 8) x = p.x - r.width - 14;
            if (y + r.height > altura - 8) y = p.y - r.height - 16;
        }
        dicaEl.style.left = limitar(x, 8, largura - r.width - 8) + 'px';
        dicaEl.style.top = limitar(y, 8, altura - r.height - 8) + 'px';
    }

    function esconderDica() {
        donoDica = null;
        if (dicaEl) dicaEl.hidden = true;
    }

    function ligarDica(alvo, conteudo) {
        alvo.addEventListener('pointerenter', function (e) {
            if (!ponteiroDeVerdade()) return;
            donoDica = alvo;
            dicaDoFoco = false;
            mostrarDica(conteudo(), { x: e.clientX, y: e.clientY });
        });
        alvo.addEventListener('pointermove', function (e) {
            if (donoDica === alvo) posicionarDica({ x: e.clientX, y: e.clientY });
        });
        alvo.addEventListener('pointerleave', function () {
            if (donoDica === alvo && !dicaDoFoco) esconderDica();
        });
        alvo.addEventListener('focus', function () {
            donoDica = alvo;
            dicaDoFoco = true;
            mostrarDica(conteudo(), { rect: alvo.getBoundingClientRect() });
        });
        alvo.addEventListener('blur', function () {
            if (donoDica === alvo) esconderDica();
        });
    }

    function linhasDasSeries(series, valores) {
        return series.map(function (s, k) {
            return { classe: s.classe, valor: numero.format(valores[k] || 0), nome: s.nome };
        });
    }

    function descreverValores(series, valores) {
        var total = soma(valores);
        var partes = series.map(function (s, k) { return s.nome + ': ' + numero.format(valores[k] || 0); });
        return numero.format(total) + (total === 1 ? ' registro' : ' registros') + ' (' + partes.join(', ') + ')';
    }

    // ---------- Legenda ----------

    /** Legenda das séries: quadradinho na cor da marca + nome em texto comum. */
    function legenda(series) {
        var lista = el('ul', 'grafico-legenda');
        series.forEach(function (s) {
            var item = el('li', null, null, lista);
            el('span', 'grafico-legenda__chave ' + s.classe, null, item).setAttribute('aria-hidden', 'true');
            item.appendChild(document.createTextNode(s.nome));
        });
        return lista;
    }

    // ---------- Colunas empilhadas (SVG) ----------

    function caminhoColuna(x, yTopo, largura, altura, raio) {
        var r = Math.min(raio, largura / 2, altura);
        var yBase = yTopo + altura;
        return 'M' + x + ',' + yBase +
            'V' + (yTopo + r) +
            'Q' + x + ',' + yTopo + ' ' + (x + r) + ',' + yTopo +
            'H' + (x + largura - r) +
            'Q' + (x + largura) + ',' + yTopo + ' ' + (x + largura) + ',' + (yTopo + r) +
            'V' + yBase + 'Z';
    }

    function texto(pai, x, y, conteudo, classe, ancora) {
        var t = svg('text', { x: x, y: y, class: classe, 'text-anchor': ancora || 'middle' }, pai);
        t.textContent = conteudo;
        return t;
    }

    /**
     * Colunas empilhadas por série.
     * o.categorias: [{ chave, rotulo, rotuloLongo }]
     * o.series:     [{ chave, nome, classe }]
     * o.valores:    valores[categoria][serie]
     * o.selecionada: chave da categoria filtrada (ou null); as outras ficam esmaecidas
     * o.aoSelecionar(chave): clique/Enter numa coluna
     * o.notas(i): linhas extras da dica (opcional)
     * o.descricao: nome do gráfico para leitores de tela
     */
    function colunas(container, o) {
        var foco = chaveFocada(container);
        container.textContent = '';
        var n = o.categorias.length;
        if (!n) return;

        var largura = Math.max(260, Math.floor(container.clientWidth || 600));
        var alturaPlot = o.altura || 190;
        var topo = 22;
        var base = 26;
        var esquerda = 40;
        var direita = 6;
        var larguraPlot = largura - esquerda - direita;
        var totais = o.valores.map(soma);
        var maior = Math.max.apply(null, totais);
        var escala = escalaRedonda(maior, 4);
        var yBase = topo + alturaPlot;
        function y(v) { return yBase - (v / escala.maximo) * alturaPlot; }

        var raiz = svg('svg', {
            class: 'grafico-svg',
            width: largura,
            height: topo + alturaPlot + base,
            viewBox: '0 0 ' + largura + ' ' + (topo + alturaPlot + base),
            role: 'group',
            'aria-label': o.descricao
        }, container);

        // Grade e eixo y (linhas finas; a de base um tom mais forte)
        for (var t = 0; t <= escala.maximo; t += escala.passo) {
            svg('line', {
                x1: esquerda, x2: largura - direita, y1: y(t), y2: y(t),
                class: t === 0 ? 'grafico-base' : 'grafico-grade'
            }, raiz);
            texto(raiz, esquerda - 8, y(t) + 4, numero.format(t), 'grafico-eixo', 'end');
        }

        var banda = larguraPlot / n;
        var larguraColuna = limitar(Math.floor(banda * 0.62), 2, 24);
        var maiorRotulo = 0;
        o.categorias.forEach(function (c) { maiorRotulo = Math.max(maiorRotulo, String(c.rotulo).length); });
        var pularRotulos = Math.max(1, Math.ceil((maiorRotulo * 6.4 + 10) / banda));

        var alvos = [];
        var indiceMaior = totais.indexOf(maior);
        o.categorias.forEach(function (cat, i) {
            var x0 = esquerda + banda * i;
            var centro = x0 + banda / 2;
            var g = svg('g', {
                class: 'grafico-coluna' + (o.aoSelecionar ? ' is-clicavel' : ''),
                'data-chave': String(cat.chave),
                role: o.aoSelecionar ? 'button' : 'img',
                'aria-label': (cat.rotuloLongo || cat.rotulo) + ': ' + descreverValores(o.series, o.valores[i])
            }, raiz);
            if (o.aoSelecionar) g.setAttribute('aria-pressed', String(o.selecionada === cat.chave));
            if (o.selecionada !== null && o.selecionada !== undefined) {
                g.classList.add(o.selecionada === cat.chave ? 'is-selecionada' : 'is-esmaecida');
            }
            // Realce do hover/foco: a faixa inteira (alvo maior que a marca)
            svg('rect', { class: 'grafico-realce', x: x0, y: topo, width: banda, height: alturaPlot }, g);

            var valores = o.valores[i];
            var ultimoComValor = -1;
            valores.forEach(function (v, k) { if (v > 0) ultimoComValor = k; });
            var acumulado = 0;
            var primeiro = true;
            o.series.forEach(function (serie, k) {
                var v = valores[k] || 0;
                if (v <= 0) return;
                var yInferior = y(acumulado) - (primeiro ? 0 : 2); // 2px de espaço entre segmentos
                acumulado += v;
                var ySuperior = y(acumulado);
                var altura = Math.max(1, yInferior - ySuperior);
                var xColuna = centro - larguraColuna / 2;
                if (k === ultimoComValor) {
                    svg('path', { class: 'grafico-marca ' + serie.classe, d: caminhoColuna(xColuna, yInferior - altura, larguraColuna, altura, 4) }, g);
                } else {
                    svg('rect', { class: 'grafico-marca ' + serie.classe, x: xColuna, y: yInferior - altura, width: larguraColuna, height: altura }, g);
                }
                primeiro = false;
            });
            svg('rect', { class: 'grafico-alvo', x: x0, y: topo - 6, width: banda, height: alturaPlot + 6 }, g);

            if (i % pularRotulos === 0) {
                texto(raiz, centro, yBase + 18, cat.rotulo, 'grafico-eixo');
            }
            if (i === indiceMaior && maior > 0) {
                // Rótulo seletivo: só o maior total, no topo da coluna
                texto(raiz, centro, y(maior) - 6, numero.format(maior), 'grafico-rotulo-valor');
            }

            ligarDica(g, function () {
                return {
                    titulo: cat.rotuloLongo || cat.rotulo,
                    linhas: linhasDasSeries(o.series, valores).concat(o.series.length > 1 ? [{
                        valor: numero.format(soma(valores)), nome: 'total'
                    }] : []),
                    notas: o.notas ? o.notas(i) : []
                };
            });
            if (o.aoSelecionar) {
                g.addEventListener('click', function () { o.aoSelecionar(cat.chave); });
            }
            alvos.push(g);
        });

        var inicial = 0;
        o.categorias.forEach(function (c, i) { if (c.chave === o.selecionada) inicial = i; });
        focoItinerante(alvos, {
            inicial: inicial,
            aoAtivar: function (i) { if (o.aoSelecionar) o.aoSelecionar(o.categorias[i].chave); }
        });
        devolverFoco(container, foco);
    }

    // ---------- Barras horizontais ordenadas (HTML) ----------

    /**
     * Ranking em barras horizontais empilhadas por série; cada linha é um botão.
     * o.itens: [{ chave, rotulo, detalhe, valores, notas }] já ordenados
     * o.series, o.selecionada, o.aoSelecionar(chave), o.descricao
     */
    function barras(container, o) {
        var foco = chaveFocada(container);
        container.textContent = '';
        var maior = 0;
        o.itens.forEach(function (it) { maior = Math.max(maior, soma(it.valores)); });
        var lista = el('div', 'grafico-barras', null, container);
        lista.setAttribute('role', 'group');
        lista.setAttribute('aria-label', o.descricao);

        o.itens.forEach(function (it) {
            var total = soma(it.valores);
            var linha = el('button', 'grafico-barras__linha', null, lista);
            linha.type = 'button';
            linha.setAttribute('data-chave', String(it.chave));
            linha.setAttribute('aria-pressed', String(o.selecionada === it.chave));
            linha.setAttribute('aria-label', it.rotulo + (it.detalhe ? ', ' + it.detalhe : '') + ': ' + descreverValores(o.series, it.valores));
            if (o.selecionada !== null && o.selecionada !== undefined) {
                linha.classList.add(o.selecionada === it.chave ? 'is-selecionada' : 'is-esmaecida');
            }
            var rotulo = el('span', 'grafico-barras__rotulo', null, linha);
            el('span', 'grafico-barras__nome', it.rotulo, rotulo);
            if (it.detalhe) el('span', 'grafico-barras__detalhe', it.detalhe, rotulo);

            var area = el('span', 'grafico-barras__area', null, linha);
            var trilho = el('span', 'grafico-barras__trilho', null, area);
            // A barra ocupa a área menos o espaço do número no fim.
            var fracao = maior > 0 ? Math.max(0.015, total / maior) : 0;
            trilho.style.width = 'calc((100% - 3.4em) * ' + fracao.toFixed(4) + ')';
            var comValor = [];
            o.series.forEach(function (s, k) {
                if (!(it.valores[k] > 0)) return;
                var seg = el('span', 'grafico-barras__seg ' + s.classe, null, trilho);
                seg.style.flexGrow = String(it.valores[k]);
                comValor.push(seg);
            });
            if (comValor.length) comValor[comValor.length - 1].classList.add('is-ponta');
            el('span', 'grafico-barras__valor', numero.format(total), area);

            ligarDica(linha, function () {
                return {
                    titulo: it.rotulo,
                    linhas: linhasDasSeries(o.series, it.valores).concat(o.series.length > 1 ? [{
                        valor: numero.format(total), nome: 'total'
                    }] : []),
                    notas: (it.detalhe ? [it.detalhe] : []).concat(it.notas || [])
                };
            });
            if (o.aoSelecionar) linha.addEventListener('click', function () { o.aoSelecionar(it.chave); });
        });
        devolverFoco(container, foco);
    }

    // ---------- Mapa de calor (HTML) ----------

    /** Faixas da escala: até 7 tons, cada um com o intervalo de valores que representa. */
    function faixas(maximo) {
        if (!(maximo > 0)) return [];
        var quantidade = Math.min(RAMPA.length, Math.max(1, maximo));
        var lista = [];
        var anterior = 0;
        for (var b = 1; b <= quantidade; b++) {
            var limite = Math.ceil((maximo * b) / quantidade);
            var indiceCor = quantidade === 1 ? 3 : Math.round(((b - 1) * (RAMPA.length - 1)) / (quantidade - 1));
            lista.push({ de: anterior + 1, ate: limite, cor: RAMPA[indiceCor] });
            anterior = limite;
        }
        return lista;
    }

    function corDoValor(v, lista) {
        if (!(v > 0)) return null;
        for (var i = 0; i < lista.length; i++) if (v <= lista[i].ate) return lista[i].cor;
        return lista[lista.length - 1].cor;
    }

    /**
     * Mapa de calor linhas × colunas (ex.: dia da semana × hora).
     * o.linhas, o.colunas: [{ chave, rotulo, rotuloLongo }]
     * o.valores[l][c]; o.selecionada: { linha, coluna } (cada um pode ser null)
     * o.aoSelecionar(linha, coluna); o.dica(l, c) -> conteúdo da dica; o.descricao
     */
    function calor(container, o) {
        var foco = chaveFocada(container);
        container.textContent = '';
        var maximo = 0;
        o.valores.forEach(function (linha) { linha.forEach(function (v) { maximo = Math.max(maximo, v); }); });
        var escala = faixas(maximo);
        var sel = o.selecionada || {};
        var temSelecao = sel.linha !== null && sel.linha !== undefined || sel.coluna !== null && sel.coluna !== undefined;

        var grade = el('div', 'grafico-calor', null, container);
        grade.setAttribute('role', 'group');
        grade.setAttribute('aria-label', o.descricao);
        grade.style.gridTemplateColumns = 'auto repeat(' + o.colunas.length + ', minmax(14px, 1fr))';

        var larguraCelula = ((container.clientWidth || 600) - 48) / Math.max(1, o.colunas.length);
        var pular = larguraCelula < 26 ? 2 : 1;
        el('span', 'grafico-calor__canto', null, grade);
        o.colunas.forEach(function (c, ci) {
            el('span', 'grafico-calor__cabecalho', ci % pular === 0 ? c.rotulo : '', grade);
        });

        var celulas = [];
        o.linhas.forEach(function (l, li) {
            el('span', 'grafico-calor__linha', l.rotulo, grade);
            o.colunas.forEach(function (c, ci) {
                var v = o.valores[li][ci];
                var celula = el('button', 'grafico-calor__celula', null, grade);
                celula.type = 'button';
                celula.setAttribute('data-chave', l.chave + '|' + c.chave);
                var cor = corDoValor(v, escala);
                if (cor) celula.style.backgroundColor = cor;
                else celula.classList.add('is-vazia');
                var conteudo = o.dica(li, ci);
                celula.setAttribute('aria-label', conteudo.titulo + ': ' + numero.format(v) + (v === 1 ? ' registro' : ' registros'));
                if (temSelecao) {
                    var naLinha = sel.linha === null || sel.linha === undefined || sel.linha === l.chave;
                    var naColuna = sel.coluna === null || sel.coluna === undefined || sel.coluna === c.chave;
                    celula.classList.add(naLinha && naColuna ? 'is-selecionada' : 'is-esmaecida');
                }
                ligarDica(celula, function () { return o.dica(li, ci); });
                celula.addEventListener('click', function () { o.aoSelecionar(l.chave, c.chave); });
                celulas.push(celula);
            });
        });
        // Setas andam na grade; Enter/Espaço filtram pela célula.
        focoItinerante(celulas, {
            colunas: o.colunas.length,
            inicial: 0,
            aoAtivar: function (i) { celulas[i].click(); }
        });

        // Legenda da escala
        var leg = el('div', 'grafico-calor__legenda', null, container);
        leg.setAttribute('aria-hidden', 'true');
        var vazio = el('span', 'grafico-calor__faixa', null, leg);
        el('span', 'grafico-calor__amostra is-vazia', null, vazio);
        vazio.appendChild(document.createTextNode('0'));
        escala.forEach(function (f) {
            var item = el('span', 'grafico-calor__faixa', null, leg);
            el('span', 'grafico-calor__amostra', null, item).style.backgroundColor = f.cor;
            item.appendChild(document.createTextNode(f.de === f.ate ? numero.format(f.ate) : numero.format(f.de) + '–' + numero.format(f.ate)));
        });
        devolverFoco(container, foco);
    }

    // ---------- Medidores (razão contra um total) ----------

    /** itens: [{ rotulo, valor, total, detalhe }] — barra na escala azul, trilho um tom mais claro. */
    function medidores(container, itens) {
        container.textContent = '';
        var lista = el('div', 'grafico-medidores', null, container);
        itens.forEach(function (it) {
            var linha = el('div', 'grafico-medidor', null, lista);
            var cabeca = el('div', 'grafico-medidor__cabeca', null, linha);
            el('span', 'grafico-medidor__rotulo', it.rotulo, cabeca);
            var pct = it.total > 0 ? Math.round((it.valor / it.total) * 100) : 0;
            el('strong', 'grafico-medidor__valor', pct + '%', cabeca);
            var trilho = el('div', 'grafico-medidor__trilho', null, linha);
            trilho.setAttribute('role', 'meter');
            trilho.setAttribute('aria-label', it.rotulo);
            trilho.setAttribute('aria-valuemin', '0');
            trilho.setAttribute('aria-valuemax', String(it.total));
            trilho.setAttribute('aria-valuenow', String(it.valor));
            trilho.setAttribute('aria-valuetext', pct + '% (' + numero.format(it.valor) + ' de ' + numero.format(it.total) + ')');
            el('div', 'grafico-medidor__preenchido', null, trilho).style.width = (it.total > 0 ? (it.valor / it.total) * 100 : 0) + '%';
            el('div', 'grafico-medidor__detalhe', it.detalhe || (numero.format(it.valor) + ' de ' + numero.format(it.total)), linha);
        });
    }

    // ---------- Tabela (visão acessível de cada gráfico) ----------

    /** cabecalho: [{ titulo, numerico }]; linhas: [[valor, ...]] (texto ou número). */
    function tabela(container, cabecalho, linhas, legendaTabela) {
        container.textContent = '';
        var embrulho = el('div', 'tabela-wrapper', null, container);
        var t = el('table', 'tabela-compacta', null, embrulho);
        if (legendaTabela) el('caption', 'sr-only', legendaTabela, t);
        var thead = el('thead', null, null, t);
        var tr = el('tr', null, null, thead);
        cabecalho.forEach(function (c) {
            var th = el('th', c.numerico ? 'is-numero' : null, c.titulo, tr);
            th.scope = 'col';
        });
        var tbody = el('tbody', null, null, t);
        linhas.forEach(function (linha) {
            var r = el('tr', null, null, tbody);
            linha.forEach(function (v, i) {
                el('td', cabecalho[i] && cabecalho[i].numerico ? 'is-numero' : null,
                    typeof v === 'number' ? numero.format(v) : v, r);
            });
        });
        if (!linhas.length) el('p', 'estado-vazio', 'Nenhum dado para os filtros escolhidos.', container);
    }

    global.PainelGraficos = Object.freeze({
        colunas: colunas,
        barras: barras,
        calor: calor,
        medidores: medidores,
        tabela: tabela,
        legenda: legenda,
        esconderDica: esconderDica,
        RAMPA: RAMPA
    });
})(window);
