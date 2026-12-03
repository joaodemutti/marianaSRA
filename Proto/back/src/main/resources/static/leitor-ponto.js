/*
 * Tela de bater o ponto: identifica o aluno pela carteirinha.
 *
 * 1. Lê o QR Code e busca o aluno vinculado a esse código.
 * 2. Se o código ainda não estiver vinculado, pede o código de barras da
 *    carteirinha (que traz o CPF) e vincula o QR ao aluno desse CPF.
 * 3. Encontrado o aluno, preenche o formulário e segue o fluxo normal
 *    (tipo de registro e envio), inclusive no modo de voz.
 *
 * Cada resultado é mostrado na tela e falado no modo de acessibilidade.
 */
(function () {
    'use strict';

    var modal = document.getElementById('modal-leitor');
    var titulo = document.getElementById('modal-leitor-titulo');
    var camera = document.getElementById('leitor-camera');
    var video = document.getElementById('leitor-video');
    var guia = document.getElementById('leitor-guia');
    var mensagem = document.getElementById('leitor-mensagem');
    var botaoFechar = document.getElementById('leitor-fechar');
    var botaoQr = document.getElementById('btn-ler-qrcode');
    if (!modal || !botaoQr || !window.LeitorCodigoBarras) return;

    var API_BASE = (window.APP_CONFIG && window.APP_CONFIG.API_BASE_URL) || '/api';
    var ERROS = LeitorCodigoBarras.ERROS;

    // Formatos aceitos em cada etapa. Para aceitar outro, basta incluí-lo na lista.
    // O código de barras traz o CPF; a simbologia exata ainda não é conhecida.
    var MODOS = {
        qr: {
            titulo: 'Leitura da carteirinha',
            instrucao: 'Posicione o QR Code da carteirinha dentro do quadrado.',
            guia: 'qr',
            formatos: ['qr_code']
        },
        barras: {
            titulo: 'Vincular carteirinha',
            instrucao: 'Carteirinha não cadastrada. Agora leia o código de barras da carteirinha, alinhando-o com a linha vermelha.',
            guia: 'barras',
            formatos: ['code_128', 'ean_13', 'ean_8', 'code_39', 'itf', 'codabar']
        }
    };

    var MENSAGENS_ERRO = {};
    MENSAGENS_ERRO[ERROS.PERMISSAO_NEGADA] = 'Permissão para usar a câmera foi negada. Libere o acesso nas configurações do navegador.';
    MENSAGENS_ERRO[ERROS.SEM_CAMERA] = 'Nenhuma câmera foi encontrada neste dispositivo.';
    MENSAGENS_ERRO[ERROS.SEM_SUPORTE] = 'Este navegador não permite ler códigos pela câmera.';
    MENSAGENS_ERRO[ERROS.CAMERA_OCUPADA] = 'A câmera está sendo usada por outro aplicativo.';
    MENSAGENS_ERRO[ERROS.TEMPO_ESGOTADO] = 'Nenhum código foi reconhecido. Tente aproximar ou iluminar melhor o código.';
    MENSAGENS_ERRO[ERROS.ERRO_DESCONHECIDO] = 'Não foi possível ler o código. Tente novamente.';
    var ERRO_REDE = 'Não foi possível consultar o servidor. Verifique a conexão e tente novamente.';

    // Uma sessão vai da abertura até o fechamento do modal; fechar cancela tudo.
    var sessao = null;

    // --- Fala (só soa no modo de acessibilidade; funções definidas em app.js) ---
    function falar(texto) {
        if (typeof window.falar === 'function') window.falar(texto);
    }

    function mostrar(texto, falarTambem) {
        mensagem.textContent = texto;
        if (falarTambem) falar(texto);
    }

    // Estado final de erro: câmera fechada, mensagem no modal e na tela, e fala.
    function encerrarComErro(texto) {
        camera.hidden = true;
        botaoFechar.textContent = 'Fechar';
        mostrar(texto, true);
        if (typeof window.mostrarFeedback === 'function') window.mostrarFeedback(texto, 'erro-validacao');
    }

    function sessaoAtiva(s) {
        return sessao === s && !s.controle.signal.aborted;
    }

    // --- Etapas ---

    function iniciar() {
        if (typeof window.pausarAssistenteDeVoz === 'function') window.pausarAssistenteDeVoz();
        var s = { controle: new AbortController() };
        sessao = s;
        botaoFechar.textContent = 'Cancelar';
        modal.showModal();
        ler(s, MODOS.qr).then(function (codigo) {
            if (codigo !== null) buscarPorCodigo(s, codigo);
        });
    }

    // Abre a câmera no modo indicado; resolve com o valor lido ou null (cancelado/erro).
    function ler(s, modo) {
        titulo.textContent = modo.titulo;
        guia.className = 'modal-leitor__guia modal-leitor__guia--' + modo.guia;
        camera.hidden = false;
        mostrar(modo.instrucao, true);

        return LeitorCodigoBarras.ler({ video: video, signal: s.controle.signal, formatos: modo.formatos })
            .then(function (resultado) {
                camera.hidden = true;
                return resultado.valor;
            }, function (erro) {
                if (erro.codigo === ERROS.CANCELADA) {
                    // Ex.: usuário saiu da aba. A câmera já foi liberada; fecha o modal.
                    if (sessao === s && modal.open) modal.close();
                    return null;
                }
                console.warn('Leitura de código falhou:', erro.codigo, erro.causa || erro);
                if (sessaoAtiva(s)) encerrarComErro(MENSAGENS_ERRO[erro.codigo] || MENSAGENS_ERRO[ERROS.ERRO_DESCONHECIDO]);
                return null;
            });
    }

    function buscarPorCodigo(s, codigo) {
        mostrar('Buscando aluno...', false);
        chamarApi(s, '/carteirinha?codigo=' + encodeURIComponent(codigo), { method: 'GET' })
            .then(function (r) {
                if (!r) return;
                if (r.ok && r.dados.aluno) return concluir(s, r.dados);
                if (r.status === 404 && r.dados.status === 'nao_encontrado') return pedirCodigoDeBarras(s, codigo);
                encerrarComErro(r.dados.mensagem || ERRO_REDE);
            });
    }

    function pedirCodigoDeBarras(s, codigo) {
        ler(s, MODOS.barras).then(function (cpf) {
            if (cpf === null) return;
            mostrar('Vinculando carteirinha...', false);
            chamarApi(s, '/carteirinha/vincular', {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ codigo: codigo, cpf: cpf })
            }).then(function (r) {
                if (!r) return;
                if (r.ok && r.dados.aluno) return concluir(s, r.dados);
                encerrarComErro(r.dados.mensagem || ERRO_REDE);
            });
        });
    }

    // Aluno identificado: fecha o modal e devolve o fluxo ao formulário (app.js).
    function concluir(s, dados) {
        if (!sessaoAtiva(s)) return;
        sessao = null;
        modal.close();
        if (typeof window.aplicarAlunoIdentificado === 'function') {
            window.aplicarAlunoIdentificado(dados.aluno, dados.mensagem);
        }
    }

    // Resolve com { ok, status, dados } ou null se a sessão foi encerrada.
    function chamarApi(s, caminho, opcoes) {
        opcoes.signal = s.controle.signal;
        return fetch(API_BASE + caminho, opcoes)
            .then(function (resposta) {
                return resposta.json().catch(function () { return {}; }).then(function (dados) {
                    return { ok: resposta.ok, status: resposta.status, dados: dados || {} };
                });
            })
            .then(function (r) { return sessaoAtiva(s) ? r : null; }, function (erro) {
                if (!sessaoAtiva(s)) return null;
                console.warn('Falha ao consultar a carteirinha:', erro);
                encerrarComErro(ERRO_REDE);
                return null;
            });
    }

    // --- Eventos ---

    botaoQr.addEventListener('click', iniciar);

    botaoFechar.addEventListener('click', function () {
        if (modal.open) modal.close();
    });

    // Fechar (botão, Esc ou fim do fluxo) cancela câmera e consultas pendentes.
    modal.addEventListener('close', function () {
        if (sessao) {
            sessao.controle.abort();
            sessao = null;
            botaoQr.focus();
        }
    });
})();
