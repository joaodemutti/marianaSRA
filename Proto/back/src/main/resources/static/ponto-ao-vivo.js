/*
 * Modo ao vivo da tela de ponto (/?modo=ao-vivo): a câmera abre com a página e
 * fica sempre ligada, procurando QR Code e código de barras ao mesmo tempo. O
 * primeiro código encontrado é usado (no mesmo quadro, o QR Code tem
 * preferência):
 *
 * - QR Code vinculado: identifica o aluno.
 * - QR Code sem vínculo: pede o código de barras e vincula (como no modo com
 *   botões); se o código de barras estiver no mesmo campo de visão, é na hora.
 * - Código de barras: identifica pelo CPF, sem vincular o QR.
 *
 * Com o aluno identificado a busca pausa (a câmera continua ligada) até
 * Enviar Registro ou Cancelar (app.js avisa com o evento "ponto:livre");
 * aí volta a procurar. A mesma carteirinha é ignorada por alguns segundos
 * para não ser lida de novo logo depois do registro.
 */
(function () {
    'use strict';

    if (new URLSearchParams(window.location.search).get('modo') !== 'ao-vivo') return;
    if (!window.LeitorCodigoBarras) return;

    var API_BASE = (window.APP_CONFIG && window.APP_CONFIG.API_BASE_URL) || '/api';
    var ERROS = LeitorCodigoBarras.ERROS;
    // QR Code primeiro: tem preferência quando os dois aparecem no mesmo quadro.
    var FORMATOS = ['qr_code', 'code_128', 'ean_13', 'ean_8', 'code_39', 'itf', 'codabar'];
    var PROCURANDO = 'Procurando QR Code ou código de barras...';
    var ALUNO_NAO_ENCONTRADO = 'Aluno não encontrado. Procure a administração.';
    var PEDIR_CODIGO_DE_BARRAS = 'Aluno não encontrado. Leia o código de barras da carteirinha ou procure a administração.';
    var ERRO_REDE = 'Não foi possível consultar o servidor. Verifique a conexão.';
    var PRAZO_VINCULO_MS = 30000;      // espera pelo código de barras depois de um QR sem vínculo
    var IGNORAR_REPETIDO_MS = 4000;    // mesma leitura seguida
    var IGNORAR_APOS_FIM_MS = 10000;   // carteirinha que acabou de registrar ou cancelar

    var MENSAGENS_CAMERA = {};
    MENSAGENS_CAMERA[ERROS.PERMISSAO_NEGADA] = 'Permissão para usar a câmera foi negada. Libere o acesso nas configurações do navegador e recarregue a página.';
    MENSAGENS_CAMERA[ERROS.SEM_CAMERA] = 'Nenhuma câmera foi encontrada neste dispositivo.';
    MENSAGENS_CAMERA[ERROS.SEM_SUPORTE] = 'Este navegador não permite ler códigos pela câmera.';
    MENSAGENS_CAMERA[ERROS.CAMERA_OCUPADA] = 'A câmera está sendo usada por outro aplicativo.';

    // --- Interface: troca os botões de leitura pelo painel ao vivo ---
    document.getElementById('leitura-botoes').hidden = true;
    document.getElementById('ao-vivo').hidden = false;
    document.getElementById('link-modo-ao-vivo').hidden = true;
    document.getElementById('link-modo-botoes').hidden = false;
    var titulo = document.querySelector('.identificacao__titulo');
    if (titulo) titulo.textContent = 'Aproxime a carteirinha da câmera (QR Code ou código de barras):';
    var status = document.getElementById('ao-vivo-status');
    var botaoManual = document.getElementById('ao-vivo-manual');
    var video = document.getElementById('ao-vivo-video');

    // procurando | consultando | vincular | manual | identificado
    var estado = 'procurando';
    var codigoPendente = null;
    var prazoVinculo = null;
    var valoresDoAluno = [];
    var ignorarAte = {};

    function mostrarStatus(texto) { status.textContent = texto; }
    function feedback(texto, tipo) { if (typeof window.mostrarFeedback === 'function') window.mostrarFeedback(texto, tipo); }
    function falarSempre(texto) { if (typeof window.falarSempre === 'function') window.falarSempre(texto); }

    function ignorar(valor, ms) {
        ignorarAte[valor] = Date.now() + ms;
    }

    function ignorado(valor) {
        return (ignorarAte[valor] || 0) > Date.now();
    }

    function voltarAProcurar() {
        clearTimeout(prazoVinculo);
        modoConfirmacao(false);
        if (botaoManual) botaoManual.hidden = true;
        estado = 'procurando';
        codigoPendente = null;
        mostrarStatus(PROCURANDO);
        leitor.retomar();
    }

    // textoFala: o que é falado, quando diferente do que aparece (ex.: sem o CPF).
    function erroDaLeitura(texto, textoFala) {
        feedback(texto, 'erro-validacao');
        falarSempre(textoFala || texto);
        voltarAProcurar();
    }

    // Com o aluno identificado a câmera sai da tela e o formulário pede a
    // confirmação (tipo + Enviar Registro); volta quando a tela fica livre.
    function modoConfirmacao(ligado) {
        document.body.classList.toggle('ponto-confirmando', ligado);
        if (ligado) {
            var form = document.getElementById('formulario-registro');
            if (form && form.scrollIntoView) form.scrollIntoView({ block: 'start', behavior: 'smooth' });
        }
    }

    function identificado(dados) {
        clearTimeout(prazoVinculo);
        modoConfirmacao(true);
        if (botaoManual) botaoManual.hidden = true;
        estado = 'identificado';
        codigoPendente = null;
        leitor.pausar();
        mostrarStatus('Aluno identificado. Escolha o tipo de registro e envie, ou cancele.');
        if (typeof window.aplicarAlunoIdentificado === 'function') {
            window.aplicarAlunoIdentificado(dados.aluno, dados.mensagem);
        }
    }

    function chamarApi(caminho, opcoes) {
        return fetch(API_BASE + caminho, opcoes).then(function (resposta) {
            return resposta.json().catch(function () { return {}; }).then(function (dados) {
                return { ok: resposta.ok, status: resposta.status, dados: dados || {} };
            });
        });
    }

    function postJson(caminho, corpo) {
        return chamarApi(caminho, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify(corpo)
        });
    }

    // Resposta das buscas pelo CPF (código de barras direto ou no vínculo).
    // O CPF lido aparece na tela (para conferir a leitura), mas não é falado.
    function comLido(mensagem, valorLido) {
        return mensagem.replace(/\.\s*/, ' (' + LeitorCodigoBarras.descreverLido(valorLido) + '). ');
    }

    function tratarRespostaPorCpf(r, valorLido) {
        if (r.ok && r.dados.aluno) return identificado(r.dados);
        if (r.status === 404) return erroDaLeitura(comLido(ALUNO_NAO_ENCONTRADO, valorLido), ALUNO_NAO_ENCONTRADO);
        if (r.dados.status === 'cpf_invalido') return erroDaLeitura(comLido(r.dados.mensagem, valorLido), r.dados.mensagem);
        erroDaLeitura(r.dados.mensagem || ERRO_REDE);
    }

    function consultarQr(codigo) {
        estado = 'consultando';
        mostrarStatus('Buscando aluno...');
        chamarApi('/carteirinha?codigo=' + encodeURIComponent(codigo), { method: 'GET' }).then(function (r) {
            if (r.ok && r.dados.aluno) return identificado(r.dados);
            if (r.status === 404 && r.dados.status === 'nao_encontrado') {
                // QR sem vínculo: espera o código de barras para vincular.
                estado = 'vincular';
                codigoPendente = codigo;
                mostrarStatus('Agora mostre o código de barras da carteirinha para a câmera.');
                feedback(PEDIR_CODIGO_DE_BARRAS, 'erro-validacao');
                falarSempre(PEDIR_CODIGO_DE_BARRAS);
                if (botaoManual && typeof window.abrirVinculoManual === 'function') botaoManual.hidden = false;
                prazoVinculo = setTimeout(function () {
                    if (estado !== 'vincular') return;
                    feedback('O código de barras não foi lido a tempo. Aproxime a carteirinha de novo.', 'erro-validacao');
                    voltarAProcurar();
                }, PRAZO_VINCULO_MS);
                return;
            }
            erroDaLeitura(r.dados.mensagem || ERRO_REDE);
        }, function () { erroDaLeitura(ERRO_REDE); });
    }

    function consultarCpf(cpf) {
        estado = 'consultando';
        mostrarStatus('Buscando aluno...');
        postJson('/carteirinha/cpf', { cpf: cpf }).then(function (r) { tratarRespostaPorCpf(r, cpf); },
            function () { erroDaLeitura(ERRO_REDE); });
    }

    function vincular(codigo, cpf) {
        clearTimeout(prazoVinculo);
        estado = 'consultando';
        mostrarStatus('Vinculando carteirinha...');
        postJson('/carteirinha/vincular', { codigo: codigo, cpf: cpf }).then(function (r) { tratarRespostaPorCpf(r, cpf); },
            function () { erroDaLeitura(ERRO_REDE); });
    }

    // Devolve sempre false, para que todos os códigos do quadro sejam
    // oferecidos: o QR que espera vínculo é pulado e o código de barras ao lado
    // dele é usado; depois que a consulta começa, os demais só são guardados
    // como da mesma carteirinha.
    function aoDetectar(lido) {
        if (estado === 'consultando' || estado === 'identificado' || estado === 'manual') {
            // Outros códigos da mesma carteirinha (ex.: o código de barras ao lado
            // do QR já vinculado): guardados para não serem lidos logo depois do fim.
            if (valoresDoAluno.indexOf(lido.valor) === -1) valoresDoAluno.push(lido.valor);
            return false;
        }
        if (lido.formato === 'qr_code' && estado === 'vincular' && lido.valor === codigoPendente) return false;
        if (ignorado(lido.valor)) return false;
        ignorar(lido.valor, IGNORAR_REPETIDO_MS);

        if (lido.formato === 'qr_code') {
            valoresDoAluno = [lido.valor];
            consultarQr(lido.valor);
        } else if (estado === 'vincular') {
            valoresDoAluno.push(lido.valor);
            vincular(codigoPendente, lido.valor);
        } else {
            valoresDoAluno = [lido.valor];
            consultarCpf(lido.valor);
        }
        return false;
    }

    function aoErroCamera(erro) {
        var texto = MENSAGENS_CAMERA[erro.codigo] || 'Não foi possível abrir a câmera. Recarregue a página.';
        console.warn('Câmera ao vivo:', erro.codigo, erro.causa || erro);
        mostrarStatus(texto);
        feedback(texto, 'erro-validacao');
    }

    // QR sem vínculo e código de barras que não lê: a administração vincula
    // digitando o CPF e um código do app autenticador (modal de leitor-ponto.js).
    if (botaoManual) {
        botaoManual.addEventListener('click', function () {
            if (estado !== 'vincular' || typeof window.abrirVinculoManual !== 'function') return;
            clearTimeout(prazoVinculo);
            estado = 'manual';
            leitor.pausar();
            botaoManual.hidden = true;
            mostrarStatus('Vínculo pela administração: digite o CPF e o código do app autenticador.');
            window.abrirVinculoManual(codigoPendente, {
                aoConcluir: identificado,
                aoFechar: voltarAProcurar
            });
        });
    }

    var leitor = LeitorCodigoBarras.continuo({
        video: video,
        formatos: FORMATOS,
        aoDetectar: aoDetectar,
        aoErro: aoErroCamera,
        // Código de barras só vale com os dígitos do CPF certos (descarta leitura parcial).
        validar: LeitorCodigoBarras.cpfOuQr
    });
    mostrarStatus(PROCURANDO);

    // app.js avisa quando a tela fica livre (registro enviado, cancelado, expirado).
    document.addEventListener('ponto:livre', function (evento) {
        // A carteirinha que acabou de ser usada provavelmente ainda está na frente da câmera.
        valoresDoAluno.forEach(function (v) { ignorar(v, IGNORAR_APOS_FIM_MS); });
        valoresDoAluno = [];
        if (evento.detail && evento.detail.motivo === 'assistente') {
            if (estado !== 'identificado') return;
        }
        voltarAProcurar();
    });
})();
