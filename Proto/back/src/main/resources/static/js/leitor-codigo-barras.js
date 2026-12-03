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
 * validar (opcional): confere cada código lido antes de aceitá-lo (ex.:
 * LeitorCodigoBarras.cpfOuQr confere os dígitos do CPF). Um código recusado
 * é ignorado e a busca continua: com a imagem ruim, o leitor às vezes lê só
 * parte das barras. Se o mesmo valor recusado aparecer em
 * REPETICOES_PARA_ACEITAR análises seguidas, ele é aceito assim mesmo (um
 * código que não é CPF chega a quem chamou, que mostra o que foi lido).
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
    var REPETICOES_PARA_ACEITAR = 3;
    var JANELA_REPETICAO_MS = 6000;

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

    /** Junta vários leitores: analisa com todos ao mesmo tempo e une os resultados. */
    function detectorCombinado(leitores) {
        return {
            leitores: leitores.length,
            detect: function (fonte) {
                return Promise.all(leitores.map(function (l) {
                    return l.detect(fonte).catch(function () { return []; });
                })).then(unirResultados);
            }
        };
    }

    function unirResultados(listas) {
        var vistos = {};
        var todos = [];
        listas.forEach(function (lista) {
            (lista || []).forEach(function (c) {
                var chave = c.format + '|' + c.rawValue;
                if (!vistos[chave]) { vistos[chave] = true; todos.push(c); }
            });
        });
        return todos;
    }

    /** Analisa todas as versões do quadro ao mesmo tempo (normal e espelhada...). */
    function detectarQuadro(detector, video, n) {
        return Promise.all(fontesDoQuadro(video, n).map(function (fonte) {
            return detector.detect(fonte);
        })).then(unirResultados);
    }

    function obterDetector(formatos) {
        var chave = formatos.slice().sort().join(',');
        if (detectores[chave]) return detectores[chave];

        // Os dois leitores rodam juntos o tempo todo: o nativo do navegador
        // (quando existe e aceita os formatos) e o ZXing; vale o que qualquer
        // um achar. Se um faltar ou não carregar, o outro segue sozinho.
        detectores[chave] = nativoAtende(formatos).then(function (temNativo) {
            var nativo = temNativo ? new global.BarcodeDetector({ formats: formatos }) : null;
            var zxing = typeof global.WebAssembly === 'object'
                ? carregarPonyfill().then(function (api) {
                    return new api.BarcodeDetector({ formats: formatos });
                }, function (erro) {
                    if (!nativo) throw erro;
                    console.warn('ZXing não carregou; seguindo só com o leitor nativo.', erro);
                    return null;
                })
                : Promise.resolve(null);
            return zxing.then(function (z) {
                var leitores = [nativo, z].filter(Boolean);
                if (!leitores.length) {
                    throw LeituraErro(ERROS.SEM_SUPORTE, 'O navegador não tem leitor de códigos nem WebAssembly.');
                }
                return detectorCombinado(leitores);
            });
        }).catch(function (erro) {
            delete detectores[chave];
            throw erro;
        });
        return detectores[chave];
    }

    // ---------- Conferência das leituras ----------

    /** Devolve aceitar(codigo): true se o código passa em validar ou já se repetiu o bastante. */
    function filtroDeLeituras(validar) {
        var recusados = {};
        return function aceitar(codigo) {
            if (typeof validar !== 'function' || validar(codigo.rawValue, codigo.format)) return true;
            var agora = Date.now();
            var chave = codigo.format + '|' + codigo.rawValue;
            var r = recusados[chave];
            if (!r || r.ate < agora) r = recusados[chave] = { vezes: 0, ate: agora + JANELA_REPETICAO_MS };
            r.vezes++;
            return r.vezes >= REPETICOES_PARA_ACEITAR;
        };
    }

    /**
     * Os 11 dígitos do CPF contido no valor lido, ou '' se não parecer um CPF.
     * Aceita pontos, traços e espaços, e zeros extras à esquerda (o ITF só
     * codifica quantidade par de dígitos).
     */
    function digitosCpf(valor) {
        var texto = String(valor == null ? '' : valor).trim();
        if (!/^[\d.\-\s]+$/.test(texto)) return '';
        var digitos = texto.replace(/\D/g, '').replace(/^0+(?=\d{11}$)/, '');
        return digitos.length >= 8 && digitos.length <= 11 ? ('00000000000' + digitos).slice(-11) : '';
    }

    /** CPF com dígitos verificadores corretos (leitura parcial quase nunca passa). */
    function cpfValido(valor) {
        var d = digitosCpf(valor);
        if (!d || /^(\d)\1{10}$/.test(d)) return false;
        for (var t = 9; t < 11; t++) {
            var soma = 0;
            for (var i = 0; i < t; i++) soma += Number(d[i]) * (t + 1 - i);
            if ((soma * 10) % 11 % 10 !== Number(d[t])) return false;
        }
        return true;
    }

    /** Validador para a carteirinha: QR Code passa; código de barras precisa ser um CPF válido. */
    function cpfOuQr(valor, formato) {
        return formato === 'qr_code' || cpfValido(valor);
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
                // Mais pixels ajudam no código de barras (barras finas); a câmera
                // usa o máximo que tiver até isso.
                width: { ideal: 1920 },
                height: { ideal: 1080 }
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

    // ---------- Versões do quadro ----------
    // Cada análise usa ao mesmo tempo a imagem normal e a espelhada de volta
    // (webcams e câmeras frontais podem espelhar). As análises se revezam em:
    //  1. o quadro como veio da câmera;
    //  2. o centro ampliado 2×: em webcam de PC o código de barras fica pequeno
    //     e, ampliado, as barras finas chegam ao leitor com o dobro de pixels;
    //  3. nitidez realçada (unsharp mask) em metade do tamanho: recupera
    //     código desfocado (webcam de foco fixo, carteirinha perto demais).
    var FRACAO_CENTRO = 0.5;
    var canvases = {};

    function desenhar(video, espelhar, ampliarCentro) {
        var chave = (espelhar ? 'e' : 'n') + (ampliarCentro ? 'c' : 't');
        var w = video.videoWidth;
        var h = video.videoHeight;
        var canvas = canvases[chave] || (canvases[chave] = document.createElement('canvas'));
        if (canvas.width !== w) canvas.width = w;
        if (canvas.height !== h) canvas.height = h;
        var ctx = canvas.getContext('2d', { willReadFrequently: true });
        ctx.imageSmoothingEnabled = true;
        ctx.setTransform(espelhar ? -1 : 1, 0, 0, 1, espelhar ? w : 0, 0);
        if (ampliarCentro) {
            var cw = w * FRACAO_CENTRO;
            var ch = h * FRACAO_CENTRO;
            ctx.drawImage(video, (w - cw) / 2, (h - ch) / 2, cw, ch, 0, 0, w, h);
        } else {
            ctx.drawImage(video, 0, 0, w, h);
        }
        ctx.setTransform(1, 0, 0, 1, 0, 0);
        return canvas;
    }

    var RAIO_NITIDEZ = 2;
    var FORCA_NITIDEZ = 2;

    /** Metade do tamanho, com nitidez realçada: original + força × (original − borrado). */
    function desenharNitido(video, espelhar) {
        var chave = 'nitido' + (espelhar ? 'e' : 'n');
        var w = Math.round(video.videoWidth / 2);
        var h = Math.round(video.videoHeight / 2);
        var canvas = canvases[chave] || (canvases[chave] = document.createElement('canvas'));
        var borrado = canvases.borrado || (canvases.borrado = document.createElement('canvas'));
        [canvas, borrado].forEach(function (c) {
            if (c.width !== w) c.width = w;
            if (c.height !== h) c.height = h;
        });
        var ctx = canvas.getContext('2d', { willReadFrequently: true });
        ctx.setTransform(espelhar ? -1 : 1, 0, 0, 1, espelhar ? w : 0, 0);
        ctx.drawImage(video, 0, 0, w, h);
        ctx.setTransform(1, 0, 0, 1, 0, 0);

        var ctxB = borrado.getContext('2d', { willReadFrequently: true });
        if (!('filter' in ctxB)) return canvas; // navegador sem filtro de canvas: segue sem realce
        ctxB.filter = 'blur(' + RAIO_NITIDEZ + 'px)';
        ctxB.drawImage(canvas, 0, 0);
        ctxB.filter = 'none';

        var orig = ctx.getImageData(0, 0, w, h);
        var bor = ctxB.getImageData(0, 0, w, h).data;
        var d = orig.data;
        for (var i = 0; i < d.length; i += 4) {
            for (var k = 0; k < 3; k++) {
                var v = d[i + k] + FORCA_NITIDEZ * (d[i + k] - bor[i + k]);
                d[i + k] = v < 0 ? 0 : (v > 255 ? 255 : v);
            }
        }
        ctx.putImageData(orig, 0, 0);
        return canvas;
    }

    /** Versões analisadas juntas na análise de número n (normal e espelhada). */
    function fontesDoQuadro(video, n) {
        switch (n % 3) {
            case 1: return [desenhar(video, false, true), desenhar(video, true, true)];
            case 2: return [desenharNitido(video, false), desenharNitido(video, true)];
            default: return [video, desenhar(video, true, false)];
        }
    }

    /** Pede foco automático contínuo, nas câmeras que permitem (ignora se não der). */
    function pedirFocoContinuo(stream) {
        try {
            var track = stream && stream.getVideoTracks()[0];
            var cap = track && typeof track.getCapabilities === 'function' ? track.getCapabilities() : null;
            if (cap && Array.isArray(cap.focusMode) && cap.focusMode.indexOf('continuous') !== -1) {
                track.applyConstraints({ advanced: [{ focusMode: 'continuous' }] }).catch(function () {});
            }
        } catch (e) { /* câmera sem esse recurso */ }
    }

    function ler(opcoes) {
        opcoes = opcoes || {};
        var video = opcoes.video;
        var signal = opcoes.signal;
        var formatos = (opcoes.formatos && opcoes.formatos.length) ? opcoes.formatos.slice() : FORMATOS_PADRAO.slice();
        var tempoLimiteMs = opcoes.tempoLimiteMs > 0 ? opcoes.tempoLimiteMs : TEMPO_LIMITE_PADRAO_MS;
        var aceitar = filtroDeLeituras(opcoes.validar);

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
                pedirFocoContinuo(s);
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

            var quadros = 0;
            function analisar(detector) {
                if (encerrada) return;
                var pronto = video.readyState >= 2 && video.videoWidth > 0;
                var deteccao = pronto ? detectarQuadro(detector, video, quadros++) : Promise.resolve([]);
                deteccao.then(function (codigos) {
                    if (encerrada) return;
                    for (var i = 0; i < codigos.length; i++) {
                        if (formatos.indexOf(codigos[i].format) !== -1 && codigos[i].rawValue && aceitar(codigos[i])) {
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

    /**
     * Leitura contínua ("ao vivo"): a câmera fica ligada e os códigos lidos
     * são oferecidos a aoDetectar({ valor, formato }). Quem chama pausa a
     * busca enquanto trata o código e retoma depois; a câmera continua aberta.
     * Se o mesmo quadro tiver mais de um código, eles são oferecidos na ordem
     * da lista "formatos" (ex.: QR Code antes do código de barras), um por
     * um, até aoDetectar devolver true (código aproveitado).
     *
     * A câmera é liberada quando a aba fica oculta e reaberta quando volta;
     * parar() libera de vez.
     *
     *   const c = LeitorCodigoBarras.continuo({ video, formatos, aoDetectar, aoErro, validar });
     *   c.pausar(); c.retomar(); c.parar();
     */
    function continuo(opcoes) {
        opcoes = opcoes || {};
        var video = opcoes.video;
        var formatos = (opcoes.formatos && opcoes.formatos.length) ? opcoes.formatos.slice() : FORMATOS_PADRAO.slice();
        var aoDetectar = opcoes.aoDetectar || function () {};
        var aoErro = opcoes.aoErro || function () {};
        var aceitar = filtroDeLeituras(opcoes.validar);
        if (!(video instanceof global.HTMLVideoElement)) {
            throw new TypeError('LeitorCodigoBarras.continuo: "video" deve ser um elemento <video>.');
        }
        if (cancelarLeituraAtual) cancelarLeituraAtual('modo-continuo');

        var parado = false;
        var pausado = false;
        var stream = null;
        var detector = null;
        var timer = null;
        var abrindo = null;

        video.setAttribute('playsinline', '');
        video.setAttribute('muted', '');
        video.muted = true;
        video.playsInline = true;

        function prioridade(formato) {
            var i = formatos.indexOf(formato);
            return i === -1 ? formatos.length : i;
        }

        function desligarCamera() {
            clearTimeout(timer);
            pararStream(stream);
            stream = null;
            try { video.pause(); } catch (e) { /* ignora */ }
            video.srcObject = null;
        }

        function ligarCamera() {
            if (parado || stream || abrindo) return abrindo;
            abrindo = Promise.all([abrirCamera(), obterDetector(formatos)]).then(function (r) {
                abrindo = null;
                if (parado || document.visibilityState === 'hidden') { pararStream(r[0]); return; }
                stream = r[0];
                detector = r[1];
                pedirFocoContinuo(stream);
                video.srcObject = stream;
                return Promise.resolve(video.play()).then(agendar);
            }).catch(function (erro) {
                abrindo = null;
                desligarCamera();
                aoErro(erro && erro.name === 'LeituraErro' ? erro
                    : LeituraErro(ERROS.ERRO_DESCONHECIDO, 'Falha ao iniciar a câmera.', erro));
            });
            return abrindo;
        }

        function agendar() {
            clearTimeout(timer);
            if (!parado && stream) timer = setTimeout(analisar, INTERVALO_ANALISE_MS);
        }

        var quadros = 0;
        function analisar() {
            if (parado || !stream || !detector) return;
            if (pausado || video.readyState < 2 || !video.videoWidth) { agendar(); return; }
            detectarQuadro(detector, video, quadros++).then(function (codigos) {
                if (parado || pausado) { agendar(); return; }
                var validos = codigos.filter(function (c) {
                    return c.rawValue && formatos.indexOf(c.format) !== -1 && aceitar(c);
                });
                validos.sort(function (a, b) { return prioridade(a.format) - prioridade(b.format); });
                for (var i = 0; i < validos.length && !pausado; i++) {
                    if (aoDetectar({ valor: validos[i].rawValue, formato: validos[i].format }) === true) break;
                }
                agendar();
            }, function (erro) {
                console.warn('Falha ao analisar a imagem da câmera:', erro);
                agendar();
            });
        }

        function aoMudarVisibilidade() {
            if (document.visibilityState === 'hidden') desligarCamera();
            else ligarCamera();
        }
        function aoSairDaTela() { controle.parar(); }

        document.addEventListener('visibilitychange', aoMudarVisibilidade);
        global.addEventListener('pagehide', aoSairDaTela);

        var controle = {
            pausar: function () { pausado = true; },
            retomar: function () { pausado = false; ligarCamera(); agendar(); },
            parar: function () {
                if (parado) return;
                parado = true;
                desligarCamera();
                document.removeEventListener('visibilitychange', aoMudarVisibilidade);
                global.removeEventListener('pagehide', aoSairDaTela);
            },
            get ligada() { return !!stream; }
        };
        ligarCamera();
        return controle;
    }

    /**
     * Descreve o que foi lido num código de barras, para mostrar na tela:
     * "CPF lido: 000.000.000-00" (aceita zeros extras à esquerda, como no ITF)
     * ou, se não for um CPF, "código lido: ...".
     */
    function descreverLido(valor) {
        var texto = String(valor == null ? '' : valor).trim();
        var cpf = digitosCpf(texto);
        if (cpf) {
            return 'CPF lido: ' + cpf.slice(0, 3) + '.' + cpf.slice(3, 6) + '.' + cpf.slice(6, 9) + '-' + cpf.slice(9);
        }
        return 'código lido: ' + (texto.length > 40 ? texto.slice(0, 40) + '…' : texto);
    }

    global.LeitorCodigoBarras = Object.freeze({
        ler: ler,
        descreverLido: descreverLido,
        cpfValido: cpfValido,
        cpfOuQr: cpfOuQr,
        continuo: continuo,
        ERROS: ERROS,
        FORMATOS_PADRAO: Object.freeze(FORMATOS_PADRAO.slice()),
        TEMPO_LIMITE_PADRAO_MS: TEMPO_LIMITE_PADRAO_MS
    });
})(window);
