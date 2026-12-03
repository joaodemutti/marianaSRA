/*
 * Tela de bater o ponto: abre a câmera, lê um código e mostra o valor num modal.
 * Versão mínima — a regra de negócio sobre o valor lido ainda será definida.
 */
(function () {
    'use strict';

    var botaoLer = document.getElementById('btn-ler-codigo');
    var modal = document.getElementById('modal-leitor');
    var video = document.getElementById('leitor-video');
    var mensagem = document.getElementById('leitor-mensagem');
    var botaoFechar = document.getElementById('leitor-fechar');
    if (!botaoLer || !modal || !window.LeitorCodigoBarras) return;

    var ERROS = LeitorCodigoBarras.ERROS;
    var MENSAGENS_ERRO = {};
    MENSAGENS_ERRO[ERROS.PERMISSAO_NEGADA] = 'Permissão para usar a câmera foi negada. Libere o acesso nas configurações do navegador.';
    MENSAGENS_ERRO[ERROS.SEM_CAMERA] = 'Nenhuma câmera foi encontrada neste dispositivo.';
    MENSAGENS_ERRO[ERROS.SEM_SUPORTE] = 'Este navegador não permite ler códigos pela câmera.';
    MENSAGENS_ERRO[ERROS.CAMERA_OCUPADA] = 'A câmera está sendo usada por outro aplicativo.';
    MENSAGENS_ERRO[ERROS.TEMPO_ESGOTADO] = 'Nenhum código foi reconhecido. Tente aproximar ou iluminar melhor o código.';
    MENSAGENS_ERRO[ERROS.ERRO_DESCONHECIDO] = 'Não foi possível ler o código. Tente novamente.';

    var controle = null;

    function mostrarMensagem(texto) {
        mensagem.textContent = texto;
    }

    function abrir() {
        controle = new AbortController();
        video.hidden = false;
        botaoFechar.textContent = 'Cancelar';
        mostrarMensagem('Aponte a câmera para o código.');
        modal.showModal();

        var leitura = controle;
        LeitorCodigoBarras.ler({ video: video, signal: leitura.signal })
            .then(function (resultado) {
                video.hidden = true;
                botaoFechar.textContent = 'Fechar';
                mensagem.textContent = '';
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
                video.hidden = true;
                botaoFechar.textContent = 'Fechar';
                mostrarMensagem(MENSAGENS_ERRO[erro.codigo] || MENSAGENS_ERRO[ERROS.ERRO_DESCONHECIDO]);
            })
            .finally(function () {
                if (controle === leitura) controle = null;
            });
    }

    function fechar() {
        if (controle) controle.abort();
        if (modal.open) modal.close();
    }

    botaoLer.addEventListener('click', abrir);
    botaoFechar.addEventListener('click', fechar);
    // Esc fecha o <dialog>: garante que a câmera seja liberada também nesse caso.
    modal.addEventListener('close', function () {
        if (controle) controle.abort();
        botaoLer.focus();
    });
})();
