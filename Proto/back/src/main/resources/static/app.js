// Tela de bater o ponto.
// O aluno se identifica pela carteirinha (leitor-ponto.js), escolhe o tipo de
// registro e envia. O token de ponto (uso único, válido por poucos minutos) fica
// num cookie HttpOnly criado pela identificação: esta página nunca o vê, e nada
// é guardado no navegador (nem localStorage).

const API_BASE = window.APP_CONFIG?.API_BASE_URL?.trim() || "/api";
const API_PONTO = `${API_BASE}/frequencia/ponto`;
// O token vale 5 minutos no servidor; a tela descarta a identificação um pouco antes.
const VALIDADE_IDENTIFICACAO_MS = 4.5 * 60 * 1000;

const form = document.querySelector("#formulario-registro");
const tipoInput = document.querySelector("#tipo-registro");
const feedbackRegistro = document.querySelector("#feedback-registro");
const btnEnviar = document.querySelector("#btn-enviar");
const btnCancelar = document.querySelector("#btn-cancelar");
// Modo ao vivo (?modo=ao-vivo): câmera sempre ligada (ponto-ao-vivo.js).
const MODO_AO_VIVO = new URLSearchParams(window.location.search).get("modo") === "ao-vivo";

// Avisa (ex.: o modo ao vivo) que a tela está livre para o próximo aluno:
// registro enviado, cancelado ou identificação expirada.
function avisarTelaLivre(motivo) {
    document.dispatchEvent(new CustomEvent("ponto:livre", { detail: { motivo } }));
}
const btnLerQr = document.querySelector("#btn-ler-qrcode");
const caixaAluno = document.querySelector("#aluno-identificado");
const nomeAluno = document.querySelector("#aluno-nome");

// === VARIÁVEIS DE ACESSIBILIDADE E SÍNTESE DE VOZ (TTS) ===
let modoVozAtivado = false;
const ecraBoasVindas = document.getElementById('ecra-boas-vindas');
const btnNormal = document.getElementById('btn-normal');

// Variável global para evitar que o Garbage Collector do Chrome mate a fala antes do onend
window._activeUtterance = null;
let fallbackSpeechTimer = null;

// Sinal sonoro (BIP mais nítido, encorpado e audível para alunos com deficiência visual)
function tocarBipDeEscuta() {
    try {
        const AudioContext = window.AudioContext || window.webkitAudioContext;
        if (!AudioContext) return;
        const ctx = new AudioContext();
        if (ctx.state === 'suspended') {
            ctx.resume();
        }

        const now = ctx.currentTime;

        // Tom 1: Tom grave de aviso (587 Hz - Ré 5)
        const osc1 = ctx.createOscillator();
        const gain1 = ctx.createGain();
        osc1.type = "sine";
        osc1.frequency.setValueAtTime(587.33, now);
        gain1.gain.setValueAtTime(0.40, now);
        gain1.gain.exponentialRampToValueAtTime(0.001, now + 0.12);
        osc1.connect(gain1);
        gain1.connect(ctx.destination);
        osc1.start(now);
        osc1.stop(now + 0.13);

        // Tom 2: Tom agudo e audível de autorização para falar (880 Hz - Lá 5, onda triangular para maior penetração acústica)
        const osc2 = ctx.createOscillator();
        const gain2 = ctx.createGain();
        osc2.type = "triangle";
        osc2.frequency.setValueAtTime(880.00, now + 0.10);
        gain2.gain.setValueAtTime(0.45, now + 0.10);
        gain2.gain.exponentialRampToValueAtTime(0.001, now + 0.38);
        osc2.connect(gain2);
        gain2.connect(ctx.destination);
        osc2.start(now + 0.10);
        osc2.stop(now + 0.40);
    } catch (e) {
        console.warn("Áudio de bip não suportado:", e);
    }
}

// Voz em português escolhida sempre da mesma forma, para não variar entre as falas.
// Sem isso o navegador usa a voz pt-BR "padrão", que pode mudar (no Chrome, a
// primeira fala às vezes sai na voz do sistema, antes de a lista carregar).
const PREFERENCIA_DE_VOZES = [
    /Google português do Brasil/i,
    /Francisca/i, /Thalita/i, /Antonio/i,   // Microsoft (Edge/Windows)
    /Luciana/i,                             // Apple (iPhone/Mac)
    /Maria/i, /Daniel/i
];
let vozEscolhida = null;

function escolherVoz() {
    if (!window.speechSynthesis) return null;
    const vozes = window.speechSynthesis.getVoices()
        .filter(v => (v.lang || "").replace("_", "-").toLowerCase().startsWith("pt-br"));
    if (!vozes.length) return null;
    for (const padrao of PREFERENCIA_DE_VOZES) {
        const achada = vozes.find(v => padrao.test(v.name));
        if (achada) return achada;
    }
    return vozes.find(v => v.localService) || vozes[0];
}

if (window.speechSynthesis) {
    vozEscolhida = escolherVoz();
    window.speechSynthesis.addEventListener?.("voiceschanged", () => { vozEscolhida = escolherVoz(); });
}

// Fala um texto e executa um callback quando a fala terminar.
// Fora do modo de voz não fala nada, a não ser com falarMesmoSemModoVoz.
function falarComCallback(texto, callbackAposFalar, falarMesmoSemModoVoz) {
    if (!texto) {
        if (callbackAposFalar) callbackAposFalar();
        return;
    }

    if (fallbackSpeechTimer) {
        clearTimeout(fallbackSpeechTimer);
        fallbackSpeechTimer = null;
    }

    window.speechSynthesis.cancel();
    pararEscuta();

    if (!modoVozAtivado && !falarMesmoSemModoVoz) {
        if (callbackAposFalar) callbackAposFalar();
        return;
    }

    const fala = new SpeechSynthesisUtterance(texto);
    fala.lang = 'pt-BR';
    fala.rate = 1.08;
    if (!vozEscolhida) vozEscolhida = escolherVoz();
    if (vozEscolhida) fala.voice = vozEscolhida;
    window._activeUtterance = fala;

    let finalizado = false;
    const concluir = () => {
        if (!finalizado) {
            finalizado = true;
            if (fallbackSpeechTimer) {
                clearTimeout(fallbackSpeechTimer);
                fallbackSpeechTimer = null;
            }
            window._activeUtterance = null;
            // Intervalo de 350ms para evitar eco e garantir que a fala do sintetizador terminou totalmente
            setTimeout(() => {
                if (callbackAposFalar) callbackAposFalar();
            }, 350);
        }
    };

    fala.onend = concluir;
    fala.onerror = (e) => {
        console.warn("Evento de síntese de fala:", e);
        concluir();
    };

    // Watchdog de segurança: se o navegador engolir o onend por bug de memória, força a conclusão
    const tempoEstimadoMs = Math.max(2500, (texto.length * 85) / fala.rate);
    fallbackSpeechTimer = setTimeout(concluir, tempoEstimadoMs + 800);

    window.speechSynthesis.speak(fala);
}

// Função de fala simples para feedback pontual
function falar(texto) {
    falarComCallback(texto, null);
}

// Fala sempre, com ou sem modo de voz (ex.: resultado da leitura da carteirinha).
function falarSempre(texto) {
    falarComCallback(texto, null, true);
}

// === SISTEMA AVANÇADO DE RECONHECIMENTO DE VOZ (SPEECH-TO-TEXT) ===
const SpeechRecognition = window.SpeechRecognition || window.webkitSpeechRecognition;
let recognition = null;
let escutando = false;
let etapaConversa = "IDLE"; // IDLE, IDENTIFICACAO, TIPO, CONFIRMACAO, ENVIANDO
let tentativasSilencio = 0;
let respostaRecebidaNesteTurno = false;
let ultimaTranscricaoCapturada = "";

function pararEscuta() {
    escutando = false;
    if (recognition) {
        try {
            recognition.abort();
        } catch (e) {}
    }
}

// Inicia escuta criando uma nova instância limpa (evita travamento do SpeechRecognition no Chrome/Edge)
function ouvirEtapaAtual() {
    if (!modoVozAtivado || etapaConversa === "IDLE") return;

    if (!SpeechRecognition) {
        falar("Seu navegador não suporta reconhecimento de voz pelo microfone. Utilize o teclado com a tecla TAB.");
        return;
    }

    // Verifica se abriu como file://
    if (window.location.protocol === "file:") {
        const msgErro = "Atenção: A página foi aberta como arquivo local (file://). Recomendamos abrir via servidor local como http://localhost:8080 ou pelo Live Server do VS Code.";
        exibirFeedback(msgErro, "erro-rede");
        falarComCallback(msgErro);
        return;
    }

    pararEscuta();
    respostaRecebidaNesteTurno = false;
    ultimaTranscricaoCapturada = "";

    try {
        recognition = new SpeechRecognition();
        recognition.lang = 'pt-BR';
        recognition.continuous = false;
        recognition.interimResults = true; // Digita em TEMPO REAL enquanto o usuário fala!
        recognition.maxAlternatives = 1;

        recognition.onstart = () => {
            escutando = true;
            console.log("🎤 Microfone ativo ouvindo etapa:", etapaConversa);
            tocarBipDeEscuta();
            atualizarIndicadorVisual(true);
        };

        recognition.onresult = (event) => {
            tentativasSilencio = 0;
            let interimTranscript = "";
            let finalTranscript = "";

            for (let i = event.resultIndex; i < event.results.length; ++i) {
                const item = event.results[i];
                if (item.isFinal) {
                    finalTranscript += item[0].transcript;
                } else {
                    interimTranscript += item[0].transcript;
                }
            }

            if (interimTranscript) {
                ultimaTranscricaoCapturada = interimTranscript.trim();
            }

            if (finalTranscript.trim()) {
                ultimaTranscricaoCapturada = finalTranscript.trim();
                console.log("🗣️ Fala final detectada:", finalTranscript);
                respostaRecebidaNesteTurno = true;
                processarRespostaPorVoz(finalTranscript.trim());
            }
        };

        recognition.onerror = (event) => {
            escutando = false;
            atualizarIndicadorVisual(false);
            console.warn("⚠️ SpeechRecognition erro:", event.error);

            if (event.error === 'no-speech') {
                repetirPerguntaAtual();
            } else if (event.error === 'not-allowed') {
                falarComCallback("O acesso ao microfone foi bloqueado. Por favor, permita o microfone nas configurações do navegador.");
                etapaConversa = "IDLE";
            } else if (event.error === 'network') {
                const msgBloqueio = "Não foi possível conectar ao serviço de voz neste navegador. Recomendamos mudar de navegador para o Microsoft Edge, ou usar o teclado com a tecla TAB.";
                console.warn("⚠️ Falha de conexão na API de voz do navegador atual:", event.error);
                exibirFeedback("Recomendamos mudar para o navegador Microsoft Edge ou usar o teclado com a tecla TAB.", "erro-rede");
                falarComCallback(msgBloqueio, () => {
                    if (btnLerQr) btnLerQr.focus();
                });
                etapaConversa = "IDLE";
            } else if (event.error !== 'aborted') {
                setTimeout(() => {
                    if (modoVozAtivado && etapaConversa !== "IDLE" && !respostaRecebidaNesteTurno) {
                        repetirPerguntaAtual();
                    }
                }, 400);
            }
        };

        recognition.onend = () => {
            escutando = false;
            atualizarIndicadorVisual(false);

            // Se o reconhecimento encerrou sem processar uma resposta final (ex: disse palavra curta "sim" e encerrou rápido)
            if (!respostaRecebidaNesteTurno && etapaConversa !== "IDLE" && modoVozAtivado) {
                if (ultimaTranscricaoCapturada) {
                    console.log("🗣️ Aproveitando transcrição capturada no encerramento:", ultimaTranscricaoCapturada);
                    respostaRecebidaNesteTurno = true;
                    processarRespostaPorVoz(ultimaTranscricaoCapturada);
                } else {
                    // Sem transcrição (silêncio ou não reconhecido): repete a pergunta após intervalo suave
                    setTimeout(() => {
                        repetirPerguntaAtual();
                    }, 350);
                }
            }
        };

        recognition.start();
    } catch (e) {
        console.error("Falha ao abrir microfone:", e);
        escutando = false;
        atualizarIndicadorVisual(false);
    }
}

// Repete a pergunta específica para a etapa atual caso o aluno não tenha respondido ou não tenha sido ouvido
function repetirPerguntaAtual() {
    if (!modoVozAtivado || etapaConversa === "IDLE") return;

    tentativasSilencio++;
    if (tentativasSilencio > 4) {
        falarComCallback("Não consegui ouvir sua resposta. Pressione a Barra de Espaço a qualquer momento para tentar novamente.");
        etapaConversa = "IDLE";
        return;
    }

    switch (etapaConversa) {
        case "IDENTIFICACAO":
            falarComCallback("Não consegui ouvir. Diga Sim para abrir a câmera e ler a carteirinha, após o sinal sonoro.", () => {
                ouvirEtapaAtual();
            });
            break;
        case "TIPO":
            falarComCallback("Não consegui ouvir. Por favor, diga Atraso ou Saída Adiantada após o sinal sonoro.", () => {
                ouvirEtapaAtual();
            });
            break;
        case "CONFIRMACAO":
            falarComCallback("Ainda aguardo sua confirmação. Para enviar o registro diga Sim, ou diga Não para recomeçar, logo após o sinal sonoro.", () => {
                ouvirEtapaAtual();
            });
            break;
        default:
            ouvirEtapaAtual();
    }
}

// Feedback visual de que o microfone está escutando a confirmação
function atualizarIndicadorVisual(ativo) {
    if (etapaConversa === "CONFIRMACAO" && ativo && feedbackRegistro) {
        feedbackRegistro.textContent = "🎤 Ouvindo: Diga 'Sim' para enviar ou 'Não' para recomeçar...";
        feedbackRegistro.className = "feedback feedback--sucesso";
        feedbackRegistro.hidden = false;
    }
}

// Inicia o fluxo conversacional: identificação pela carteirinha, tipo e confirmação
function iniciarAssistenteDeVoz() {
    pararEscuta();
    tentativasSilencio = 0;
    limparIdentificacao();
    if (form) form.reset();
    if (feedbackRegistro) feedbackRegistro.hidden = true;

    if (MODO_AO_VIVO) {
        // A câmera já está ligada: basta aproximar a carteirinha.
        etapaConversa = "IDLE";
        avisarTelaLivre("assistente");
        falarComCallback("Acessibilidade ativada! Aproxime a carteirinha da câmera.");
        return;
    }

    if (!SpeechRecognition) {
        etapaConversa = "IDLE";
        falarComCallback("Modo de acessibilidade ativado. Este navegador não reconhece fala pelo microfone. Use a tecla TAB até o botão Ler QR Code e pressione Enter para ler a carteirinha.", () => {
            if (btnLerQr) btnLerQr.focus();
        });
        return;
    }

    etapaConversa = "IDENTIFICACAO";
    falarComCallback("Acessibilidade ativada! Para se identificar, diga Sim após o sinal sonoro para abrir a câmera, e aproxime o QR Code da carteirinha.", () => {
        ouvirEtapaAtual();
    });
}

// Funções inteligentes para reconhecer variações de SIM e NÃO
function verificarAfirmacao(texto) {
    if (!texto) return false;
    const t = texto.toLowerCase()
        .normalize("NFD").replace(/[\u0300-\u036f]/g, "")
        .replace(/[.,;!?]+/g, " ")
        .trim();

    const palavrasAfirmativas = [
        "sim", "100", "sem", "si", "aham", "uhum", "uh-hum", "claro",
        "com certeza", "confirmo", "confirma", "confirmar", "confirmado",
        "pode", "pode sim", "pode enviar", "pode mandar", "envia", "enviar",
        "manda", "vai", "isso", "positivo", "correto", "ok", "certo",
        "ta bom", "beleza", "quero", "exato"
    ];

    if (t === "s") return true;

    return palavrasAfirmativas.some(p => {
        const regex = new RegExp("(^|\\s)" + p + "(\\s|$)", "i");
        return regex.test(t) || t === p;
    });
}

function verificarNegacao(texto) {
    if (!texto) return false;
    const t = texto.toLowerCase()
        .normalize("NFD").replace(/[\u0300-\u036f]/g, "")
        .replace(/[.,;!?]+/g, " ")
        .trim();

    const palavrasNegativas = [
        "nao", "nop", "cancela", "cancelar", "cancelado", "recomeca",
        "recomecar", "volta", "voltar", "errado", "espera", "parar",
        "negativo", "nunca", "nao enviar"
    ];

    return palavrasNegativas.some(p => {
        const regex = new RegExp("(^|\\s)" + p + "(\\s|$)", "i");
        return regex.test(t) || t === p;
    });
}

function pedeLeituraDaCarteirinha(texto) {
    const t = texto.toLowerCase().normalize("NFD").replace(/[\u0300-\u036f]/g, "");
    return verificarAfirmacao(texto) || /carteirinha|camera|qr|ler|abrir/.test(t);
}

// Processador do diálogo por voz
function processarRespostaPorVoz(textoOriginal) {
    if (!textoOriginal) {
        repetirPerguntaAtual();
        return;
    }

    const texto = textoOriginal.toLowerCase().trim();

    switch (etapaConversa) {
        case "IDENTIFICACAO": {
            if (pedeLeituraDaCarteirinha(texto)) {
                etapaConversa = "IDLE";
                if (typeof window.iniciarLeituraQr === "function") window.iniciarLeituraQr();
            } else if (verificarNegacao(texto)) {
                etapaConversa = "IDLE";
                falarComCallback("Tudo bem. Pressione a Barra de Espaço quando quiser registrar.");
            } else {
                falarComCallback("Não entendi. Diga Sim para abrir a câmera e ler a carteirinha, após o sinal sonoro.", () => {
                    ouvirEtapaAtual();
                });
            }
            break;
        }

        case "TIPO": {
            const tipoDetectado = identificarTipo(texto);
            if (!tipoDetectado) {
                falarComCallback("Não identifiquei. Por favor, diga apenas Atraso ou Saída Adiantada após o sinal sonoro.", () => {
                    ouvirEtapaAtual();
                });
                return;
            }

            tipoInput.value = tipoDetectado;
            tipoInput.focus();

            etapaConversa = "CONFIRMACAO";
            const nome = identificacao ? identificacao.nome : "";
            falarComCallback(`Resumo: ${nome}, registro de ${tipoDetectado}. Posso confirmar o envio? Diga Sim para enviar ou Não para recomeçar, após o sinal sonoro.`, () => {
                ouvirEtapaAtual();
            });
            break;
        }

        case "CONFIRMACAO": {
            if (verificarAfirmacao(texto)) {
                enviarRegistro("Voz");
            } else if (verificarNegacao(texto)) {
                limparIdentificacao();
                if (form) form.reset();
                if (MODO_AO_VIVO) {
                    etapaConversa = "IDLE";
                    avisarTelaLivre("cancelado");
                    falarComCallback("Registro cancelado. Aproxime a carteirinha da câmera para começar de novo.");
                    break;
                }
                etapaConversa = "IDENTIFICACAO";
                falarComCallback("Registro cancelado. Para começar de novo, diga Sim após o sinal sonoro para ler a carteirinha.", () => {
                    ouvirEtapaAtual();
                });
            } else {
                falarComCallback("Não entendi sua resposta. Para enviar o registro diga Sim, ou diga Não para recomeçar, logo após o sinal sonoro.", () => {
                    ouvirEtapaAtual();
                });
            }
            break;
        }

        default:
            ouvirEtapaAtual();
    }
}

function identificarTipo(texto) {
    const t = texto.toLowerCase();
    if (t.includes("adiantad") || t.includes("saída") || t.includes("saida") || t.includes("sair mais cedo") || t.includes("cedo")) {
        return "Saída Adiantada";
    }
    if (t.includes("atraso") || t.includes("atrasad") || t.includes("cheguei tarde") || t.includes("tarde")) {
        return "Atraso";
    }
    return null;
}

// === IDENTIFICAÇÃO PELA CARTEIRINHA (chamado por leitor-ponto.js) ===
let identificacao = null; // { nome } — o token está no cookie HttpOnly
let timerIdentificacao = null;

function mostrarFeedback(mensagem, tipo) {
    feedbackRegistro.textContent = mensagem;
    feedbackRegistro.className = `feedback feedback--${tipo}`;
    feedbackRegistro.hidden = false;
}

function exibirFeedback(mensagem, tipo) {
    mostrarFeedback(mensagem, tipo);
    falar(mensagem);
}

function limparIdentificacao() {
    identificacao = null;
    clearTimeout(timerIdentificacao);
    if (caixaAluno) caixaAluno.hidden = true;
    if (nomeAluno) nomeAluno.textContent = "";
    if (btnEnviar) btnEnviar.disabled = true;
    if (btnCancelar) btnCancelar.disabled = true;
}

// Botão Cancelar: descarta o aluno identificado sem registrar.
function cancelarRegistro() {
    if (!identificacao) return;
    pausarAssistenteDeVoz();
    limparIdentificacao();
    if (form) form.reset();
    mostrarFeedback("Registro cancelado.", "erro-validacao");
    falarSempre("Registro cancelado.");
    avisarTelaLivre("cancelado");
}

// Interrompe fala e escuta do assistente enquanto a câmera está aberta.
function pausarAssistenteDeVoz() {
    pararEscuta();
    if (window.speechSynthesis) window.speechSynthesis.cancel();
    if (etapaConversa !== "ENVIANDO") etapaConversa = "IDLE";
}

// Aluno identificado: mostra o nome, libera o envio e segue o fluxo
// (tipo de registro e envio). O resultado é falado sempre.
function aplicarAlunoIdentificado(aluno, mensagem) {
    limparIdentificacao();
    identificacao = { nome: aluno.nome };
    nomeAluno.textContent = aluno.nome;
    caixaAluno.hidden = false;
    btnEnviar.disabled = false;
    if (btnCancelar) btnCancelar.disabled = false;
    mostrarFeedback(mensagem, "sucesso");

    timerIdentificacao = setTimeout(() => {
        if (etapaConversa === "ENVIANDO") return;
        limparIdentificacao();
        exibirFeedback("A identificação expirou. Leia a carteirinha novamente.", "erro-validacao");
        avisarTelaLivre("expirado");
    }, VALIDADE_IDENTIFICACAO_MS);

    if (modoVozAtivado && SpeechRecognition) {
        etapaConversa = "TIPO";
        falarComCallback(`${mensagem} Qual é o tipo de registro? Diga Atraso ou Saída Adiantada após o sinal sonoro.`, () => {
            if (tipoInput) tipoInput.focus();
            ouvirEtapaAtual();
        });
    } else {
        if (tipoInput) tipoInput.focus();
        falarSempre(modoVozAtivado ? `${mensagem} Selecione o tipo de registro e envie.` : mensagem);
    }
}

// Envia o registro; o navegador manda junto o cookie HttpOnly do token.
async function enviarRegistro(origemRegistro) {
    if (!identificacao) {
        exibirFeedback("Leia a carteirinha antes de enviar o registro.", "erro-validacao");
        return;
    }

    const emModoVoz = origemRegistro === "Voz";
    if (emModoVoz) {
        etapaConversa = "ENVIANDO";
        falarComCallback("Enviando o seu registro, aguarde um momento...");
    }
    btnEnviar.disabled = true;
    if (btnCancelar) btnCancelar.disabled = true;

    try {
        const resposta = await fetch(API_PONTO, {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ tipo: tipoInput.value, origemRegistro })
        });
        const dados = await resposta.json().catch(() => ({}));

        // Com resposta do servidor o token já foi usado (ou é inválido): descarta.
        limparIdentificacao();
        if (form) form.reset();
        etapaConversa = "IDLE";

        if (resposta.ok) {
            mostrarFeedback(`${dados.tipo} registrado com sucesso para ${dados.nome} às ${dados.horario}.`, "sucesso");
            // A confirmação é falada sempre, com ou sem o modo de acessibilidade.
            if (modoVozAtivado && !MODO_AO_VIVO) {
                falarComCallback(`${dados.mensagemVoz} Para um novo registro, pressione a Barra de Espaço.`);
            } else {
                falarSempre(dados.mensagemVoz);
            }
            avisarTelaLivre("registrado");
        } else {
            exibirFeedback(dados.mensagemVoz || "O registro foi recusado. Leia a carteirinha novamente.", "erro-validacao");
            avisarTelaLivre("recusado");
        }
    } catch (error) {
        // Sem resposta: mantém a identificação para tentar de novo.
        btnEnviar.disabled = !identificacao;
        if (btnCancelar) btnCancelar.disabled = !identificacao;
        if (emModoVoz) etapaConversa = "IDLE";
        exibirFeedback("Não foi possível registrar. Verifique a conexão e tente novamente.", "erro-rede");
    }
}

form.addEventListener("submit", (event) => {
    event.preventDefault();
    enviarRegistro(modoVozAtivado ? "Voz" : "Manual");
});

if (btnCancelar) btnCancelar.addEventListener("click", cancelarRegistro);

// === LÓGICA DE INICIALIZAÇÃO E TECLADO ===

// 1. Interação com a tela de Boas-vindas ou reinício por Barra de Espaço
document.addEventListener('keydown', function(event) {
    if (document.querySelector('dialog[open]')) return;

    // Se a tela de boas vindas estiver visível e a tecla for Espaço:
    if (ecraBoasVindas && ecraBoasVindas.style.display !== 'none' && event.code === 'Space') {
        event.preventDefault();
        modoVozAtivado = true;
        ecraBoasVindas.style.display = 'none';
        iniciarAssistenteDeVoz();
        return;
    }

    // Se já estiver na tela principal e pressionar a Barra de Espaço fora de campos:
    if (modoVozAtivado && event.code === 'Space' && document.activeElement.tagName !== 'SELECT'
            && document.activeElement.tagName !== 'BUTTON') {
        event.preventDefault();
        iniciarAssistenteDeVoz();
    }
});

if (btnNormal) {
    btnNormal.addEventListener('click', () => {
        ecraBoasVindas.style.display = 'none'; // Apenas esconde a tela, voz continua desligada
    });
}

// 2. Leitura dos elementos com a tecla TAB (Focus) no modo de voz
document.querySelectorAll('button, select').forEach(elemento => {
    elemento.addEventListener('focus', () => {
        // Se estiver ativamente em fluxo de pergunta por voz, não interrompe com leitura de focus
        if (etapaConversa !== "IDLE") return;
        if (elemento.closest('dialog')) return;

        let textoParaLer = elemento.getAttribute('aria-label') || elemento.innerText || elemento.name;
        if (elemento.id === 'tipo-registro') {
            textoParaLer = "Selecione o tipo de registro. Use as setas para cima e para baixo para mudar.";
        }
        falar(textoParaLer);
    });
});
