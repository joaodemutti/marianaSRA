/*
 * Leitor de código de barras pela câmera (ao vivo, no navegador).
 *
 * Uso:
 *   const controle = new AbortController();
 *   try {
 *     const { valor, formato } = await LeitorCodigoBarras.ler({
 *       video: elementoVideo,        // <video> onde a câmera é exibida
 *       signal: controle.signal,     // controle.abort() cancela a leitura
 *       formatos: ['ean_13'],        // opcional (padrão: FORMATOS_PADRAO)
 *       tempoLimiteMs: 30000         // opcional (padrão: TEMPO_LIMITE_PADRAO_MS)
 *     });
 *   } catch (erro) {
 *     // erro.codigo: um dos valores de LeitorCodigoBarras.ERROS
 *     // erro.causa: erro original do navegador (quando houver)
 *   }
 *
 * A câmera é sempre liberada ao final: leitura, erro, cancelamento,
 * tempo esgotado ou saída da tela. Nenhuma imagem sai do navegador.
 *
 * Usa a API nativa BarcodeDetector quando ela existe e aceita todos os
 * formatos pedidos; caso contrário carrega o ponyfill local (ZXing em
 * WebAssembly) de /vendor. Nada é buscado fora da própria aplicação.
 */
(function (global) {
    'use strict';

    // Formatos aceitos por padrão. Nomes conforme a especificação BarcodeDetector:
    // https://developer.mozilla.org/docs/Web/API/Barcode_Detection_API#supported_barcode_formats
    var FORMATOS_PADRAO = ['ean_13', 'code_128', 'qr_code'];
    var TEMPO_LIMITE_PADRAO_MS = 30000;
    var INTERVALO_ANALISE_MS = 120;

    var ERROS = Object.freeze({
        PERMISSAO_NEGADA: 'PERMISSAO_NEGADA',   // usuário ou navegador negou acesso à câmera
        SEM_CAMERA: 'SEM_CAMERA',               // nenhuma câmera encontrada
        SEM_SUPORTE: 'SEM_SUPORTE',             // navegador sem câmera/WebAssembly, ou página fora de HTTPS
        CAMERA_OCUPADA: 'CAMERA_OCUPADA',       // câmera em uso por outro aplicativo
        TEMPO_ESGOTADO: 'TEMPO_ESGOTADO',       // nenhum código reconhecido dentro do tempo limite
        CANCELADA: 'CANCELADA',                 // abort() de quem chamou, nova leitura ou saída da tela
        ERRO_DESCONHECIDO: 'ERRO_DESCONHECIDO'  // falha inesperada (ex.: biblioteca não carregou)
    });

    // Caminhos dos arquivos locais, relativos a este script (static/js/ -> static/).
    var scriptAtual = document.currentScript;
    var RAIZ = new URL('../', scriptAtual ? scriptAtual.src : global.location.href).href;
    var CAMINHO_PONYFILL = RAIZ + 'vendor/barcode-detector-3.2.5/ponyfill.js';
    var CAMINHO_WASM = RAIZ + 'vendor/zxing-wasm-3.1.8/zxing_reader.wasm';

    function LeituraErro(codigo, mensagem, causa) {
        var erro = new Error(mensagem);
        erro.name = 'LeituraErro';
        erro.codigo = codigo;
        erro.causa = causa;
        return erro;
    }

    // ---------- Carregamento do detector ----------

    var promessaPonyfill = null;
    var detectores = {};

    function carregarPonyfill() {
        if (promessaPonyfill) return promessaPonyfill;
        promessaPonyfill = new Promise(function (resolver, rejeitar) {
            var tag = document.createElement('script');
            tag.src = CAMINHO_PONYFILL;
            tag.async = true;
            tag.onload = function () {
                var api = global.BarcodeDetectionAPI;
                if (!api || !api.BarcodeDetector) {
                    rejeitar(new Error('ponyfill carregado, mas BarcodeDetectionAPI não foi exposto'));
                    return;
                }
                // Aponta o .wasm para o arquivo local (o padrão da biblioteca é um CDN)
                // e já instancia o módulo, para que uma falha apareça antes da leitura.
                var modulo = api.prepareZXingModule({
                    overrides: {
                        locateFile: function (caminho, prefixo) {
                            return caminho.endsWith('.wasm') ? CAMINHO_WASM : prefixo + caminho;
                        }
                    },
                    fireImmediately: true
                });
                Promise.resolve(modulo).then(function () { resolver(api); }, rejeitar);
            };
            tag.onerror = function () {
                rejeitar(new Error('falha ao carregar ' + CAMINHO_PONYFILL));
            };
            document.head.appendChild(tag);
        }).catch(function (erro) {
            promessaPonyfill = null; // permite tentar de novo depois
            throw erro;
        });
        return promessaPonyfill;
    }

    function nativoAtende(formatos) {
        if (typeof global.BarcodeDetector !== 'function' ||
            typeof global.BarcodeDetector.getSupportedFormats !== 'function') {
            return Promise.resolve(false);
        }
        return global.BarcodeDetector.getSupportedFormats().then(function (suportados) {
            return formatos.every(function (f) { return suportados.indexOf(f) !== -1; });
        }, function () { return false; });
    }

    function obterDetector(formatos) {
        var chave = formatos.slice().sort().join(',');
        if (detectores[chave]) return detectores[chave];

        detectores[chave] = nativoAtende(formatos).then(function (usarNativo) {
            if (usarNativo) return new global.BarcodeDetector({ formats: formatos });
            if (typeof global.WebAssembly !== 'object') {
                throw LeituraErro(ERROS.SEM_SUPORTE, 'O navegador não suporta WebAssembly.');
            }
            return carregarPonyfill().then(function (api) {
                return new api.BarcodeDetector({ formats: formatos });
            });
        }).catch(function (erro) {
            delete detectores[chave];
            throw erro;
        });
        return detectores[chave];
    }

    // ---------- Câmera ----------

    function abrirCamera() {
        var md = global.navigator.mediaDevices;
        if (!md || typeof md.getUserMedia !== 'function') {
            var motivo = global.isSecureContext === false
                ? 'A câmera só pode ser usada em HTTPS (ou localhost).'
                : 'O navegador não permite acesso à câmera.';
            return Promise.reject(LeituraErro(ERROS.SEM_SUPORTE, motivo));
        }
        return md.getUserMedia({
            audio: false,
            video: {
                facingMode: { ideal: 'environment' },
                width: { ideal: 1280 },
                height: { ideal: 720 }
            }
        }).catch(function (erro) {
            throw traduzirErroCamera(erro);
        });
    }

    function traduzirErroCamera(erro) {
        switch (erro && erro.name) {
            case 'NotAllowedError':
            case 'SecurityError':
            case 'PermissionDeniedError':
                return LeituraErro(ERROS.PERMISSAO_NEGADA, 'Acesso à câmera negado.', erro);
            case 'NotFoundError':
            case 'DevicesNotFoundError':
            case 'OverconstrainedError':
                return LeituraErro(ERROS.SEM_CAMERA, 'Nenhuma câmera encontrada.', erro);
            case 'NotReadableError':
            case 'TrackStartError':
            case 'AbortError':
                return LeituraErro(ERROS.CAMERA_OCUPADA, 'A câmera está em uso ou não pôde ser iniciada.', erro);
            case 'TypeError':
                return LeituraErro(ERROS.SEM_SUPORTE, 'O navegador não permite acesso à câmera.', erro);
            default:
                return LeituraErro(ERROS.ERRO_DESCONHECIDO, 'Falha ao abrir a câmera.', erro);
        }
    }

    function pararStream(stream) {
        if (!stream) return;
        stream.getTracks().forEach(function (track) { track.stop(); });
    }

    // ---------- Leitura ----------

    var cancelarLeituraAtual = null;

    function ler(opcoes) {
        opcoes = opcoes || {};
        var video = opcoes.video;
        var signal = opcoes.signal;
        var formatos = (opcoes.formatos && opcoes.formatos.length) ? opcoes.formatos.slice() : FORMATOS_PADRAO.slice();
        var tempoLimiteMs = opcoes.tempoLimiteMs > 0 ? opcoes.tempoLimiteMs : TEMPO_LIMITE_PADRAO_MS;

        if (!(video instanceof global.HTMLVideoElement)) {
            return Promise.reject(new TypeError('LeitorCodigoBarras.ler: "video" deve ser um elemento <video>.'));
        }

        // Só uma leitura por vez: a anterior é cancelada.
        if (cancelarLeituraAtual) cancelarLeituraAtual('nova-leitura');

        return new Promise(function (resolver, rejeitar) {
            var encerrada = false;
            var stream = null;
            var timerAnalise = null;
            var timerLimite = null;

            function encerrar() {
                encerrada = true;
                clearTimeout(timerAnalise);
                clearTimeout(timerLimite);
                pararStream(stream);
                stream = null;
                try { video.pause(); } catch (e) { /* ignora */ }
                video.srcObject = null;
                if (signal) signal.removeEventListener('abort', aoAbortar);
                global.removeEventListener('pagehide', aoSairDaTela);
                document.removeEventListener('visibilitychange', aoMudarVisibilidade);
                if (cancelarLeituraAtual === cancelar) cancelarLeituraAtual = null;
            }

            function falhar(erro) {
                if (encerrada) return;
                encerrar();
                rejeitar(erro);
            }

            function concluir(resultado) {
                if (encerrada) return;
                encerrar();
                resolver(resultado);
            }

            function cancelar(motivo) {
                falhar(LeituraErro(ERROS.CANCELADA, 'Leitura cancelada.', motivo));
            }

            function aoAbortar() { cancelar(signal.reason || 'abort'); }
            function aoSairDaTela() { cancelar('saida-da-tela'); }
            function aoMudarVisibilidade() {
                if (document.visibilityState === 'hidden') cancelar('saida-da-tela');
            }

            if (signal && signal.aborted) {
                cancelar(signal.reason || 'abort');
                return;
            }
            cancelarLeituraAtual = cancelar;
            if (signal) signal.addEventListener('abort', aoAbortar);
            global.addEventListener('pagehide', aoSairDaTela);
            document.addEventListener('visibilitychange', aoMudarVisibilidade);

            // Necessário no Safari do iOS para tocar o vídeo inline e sem gesto extra.
            video.setAttribute('playsinline', '');
            video.setAttribute('muted', '');
            video.muted = true;
            video.playsInline = true;

            var promessaCamera = abrirCamera().then(function (s) {
                if (encerrada) { pararStream(s); return null; }
                stream = s;
                return s;
            });

            Promise.all([promessaCamera, obterDetector(formatos)]).then(function (r) {
                if (encerrada || !r[0]) return;
                var detector = r[1];
                video.srcObject = stream;
                return Promise.resolve(video.play()).then(function () {
                    if (encerrada) return;
                    timerLimite = setTimeout(function () {
                        falhar(LeituraErro(ERROS.TEMPO_ESGOTADO, 'Nenhum código reconhecido a tempo.'));
                    }, tempoLimiteMs);
                    analisar(detector);
                });
            }).catch(function (erro) {
                if (erro && erro.name === 'LeituraErro') falhar(erro);
                else falhar(LeituraErro(ERROS.ERRO_DESCONHECIDO, 'Falha ao iniciar a leitura.', erro));
            });

            function analisar(detector) {
                if (encerrada) return;
                var pronto = video.readyState >= 2 && video.videoWidth > 0;
                var deteccao = pronto ? detector.detect(video) : Promise.resolve([]);
                deteccao.then(function (codigos) {
                    if (encerrada) return;
                    for (var i = 0; i < codigos.length; i++) {
                        if (formatos.indexOf(codigos[i].format) !== -1 && codigos[i].rawValue) {
                            concluir({ valor: codigos[i].rawValue, formato: codigos[i].format });
                            return;
                        }
                    }
                    timerAnalise = setTimeout(function () { analisar(detector); }, INTERVALO_ANALISE_MS);
                }, function (erro) {
                    falhar(LeituraErro(ERROS.ERRO_DESCONHECIDO, 'Falha ao analisar a imagem da câmera.', erro));
                });
            }
        });
    }

    global.LeitorCodigoBarras = Object.freeze({
        ler: ler,
        ERROS: ERROS,
        FORMATOS_PADRAO: Object.freeze(FORMATOS_PADRAO.slice()),
        TEMPO_LIMITE_PADRAO_MS: TEMPO_LIMITE_PADRAO_MS
    });
})(window);
