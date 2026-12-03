/*
 * Tela de bater o ponto: abre a câmera, lê um código de barras ou um QR Code
 * e mostra o valor num modal.
 * Versão mínima — a regra de negócio sobre o valor lido ainda será definida.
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
    if (!modal || !window.LeitorCodigoBarras) return;

    // Modos de leitura. Para aceitar outro formato, basta incluí-lo na lista.
    // O código de barras da carteirinha traz o CPF (11 dígitos); como ainda não
    // sabemos a simbologia exata, aceitamos as lineares mais comuns.
    var MODOS = {
        barras: {
            botao: document.getElementById('btn-ler-codigo'),
            titulo: 'Leitura de código de barras',
            instrucao: 'Alinhe o código de barras com a linha vermelha.',
            formatos: ['code_128', 'ean_13', 'ean_8', 'code_39', 'itf', 'codabar']
        },
        qr: {
            botao: document.getElementById('btn-ler-qrcode'),
            titulo: 'Leitura de QR Code',
            instrucao: 'Posicione o QR Code dentro do quadrado.',
            formatos: ['qr_code']
        }
    };

    var ERROS = LeitorCodigoBarras.ERROS;
    var MENSAGENS_ERRO = {};
    MENSAGENS_ERRO[ERROS.PERMISSAO_NEGADA] = 'Permissão para usar a câmera foi negada. Libere o acesso nas configurações do navegador.';
    MENSAGENS_ERRO[ERROS.SEM_CAMERA] = 'Nenhuma câmera foi encontrada neste dispositivo.';
    MENSAGENS_ERRO[ERROS.SEM_SUPORTE] = 'Este navegador não permite ler códigos pela câmera.';
    MENSAGENS_ERRO[ERROS.CAMERA_OCUPADA] = 'A câmera está sendo usada por outro aplicativo.';
    MENSAGENS_ERRO[ERROS.TEMPO_ESGOTADO] = 'Nenhum código foi reconhecido. Tente aproximar ou iluminar melhor o código.';
    MENSAGENS_ERRO[ERROS.ERRO_DESCONHECIDO] = 'Não foi possível ler o código. Tente novamente.';

    var controle = null;
    var botaoOrigem = null;

    function finalizarComTexto(texto) {
        camera.hidden = true;
        botaoFechar.textContent = 'Fechar';
        mensagem.textContent = texto;
    }

    function abrir(modo) {
        controle = new AbortController();
        botaoOrigem = modo.botao;
        titulo.textContent = modo.titulo;
        guia.className = 'modal-leitor__guia modal-leitor__guia--' + (modo === MODOS.qr ? 'qr' : 'barras');
        camera.hidden = false;
        botaoFechar.textContent = 'Cancelar';
        mensagem.textContent = modo.instrucao;
        modal.showModal();

        var leitura = controle;
        LeitorCodigoBarras.ler({ video: video, signal: leitura.signal, formatos: modo.formatos })
            .then(function (resultado) {
                finalizarComTexto('');
                var valor = document.createElement('span');
                valor.className = 'modal-leitor__valor';
                valor.textContent = resultado.valor;
                mensagem.append('Código lido: ', valor);
            })
            .catch(function (erro) {
                if (erro.codigo === ERROS.CANCELADA) {
                    // Ex.: usuário saiu da aba. A câmera já foi liberada; fecha o modal.
                    if (controle === leitura && modal.open) modal.close();
                    return;
                }
                console.warn('Leitura de código falhou:', erro.codigo, erro.causa || erro);
                finalizarComTexto(MENSAGENS_ERRO[erro.codigo] || MENSAGENS_ERRO[ERROS.ERRO_DESCONHECIDO]);
            })
            .finally(function () {
                if (controle === leitura) controle = null;
            });
    }

    Object.keys(MODOS).forEach(function (chave) {
        var modo = MODOS[chave];
        if (modo.botao) modo.botao.addEventListener('click', function () { abrir(modo); });
    });

    botaoFechar.addEventListener('click', function () {
        if (controle) controle.abort();
        if (modal.open) modal.close();
    });
    // Esc fecha o <dialog>: garante que a câmera seja liberada também nesse caso.
    modal.addEventListener('close', function () {
        if (controle) controle.abort();
        if (botaoOrigem) botaoOrigem.focus();
    });
})();
