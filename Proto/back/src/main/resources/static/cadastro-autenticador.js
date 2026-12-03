// Cadastro de app autenticador: senha mestra -> QR Code -> confirmação com um código.
(function () {
    'use strict';

    var formIniciar = document.getElementById('form-iniciar');
    var formConfirmar = document.getElementById('form-confirmar');
    var feedback = document.getElementById('feedback');
    var codigo = document.getElementById('codigo');
    var idCadastro = null;

    function mostrar(texto, tipo) {
        feedback.textContent = texto;
        feedback.className = 'feedback feedback--' + tipo;
        feedback.hidden = false;
    }

    function enviar(url, corpo) {
        return fetch(url, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify(corpo)
        }).then(function (r) {
            return r.json().catch(function () { return {}; }).then(function (dados) {
                return { ok: r.ok, status: r.status, dados: dados };
            });
        });
    }

    codigo.addEventListener('input', function () {
        codigo.value = codigo.value.replace(/\D/g, '').slice(0, 6);
    });

    formIniciar.addEventListener('submit', function (evento) {
        evento.preventDefault();
        var senha = document.getElementById('senha').value;
        var nome = document.getElementById('nome').value.trim();
        if (!senha || !nome) {
            mostrar('Informe a senha mestra e o nome.', 'erro-validacao');
            return;
        }
        document.getElementById('btn-iniciar').disabled = true;
        enviar('/api/auth/autenticadores/iniciar', { senha: senha, nome: nome }).then(function (r) {
            if (!r.ok) {
                mostrar(r.dados.mensagem || 'Não foi possível iniciar o cadastro.', 'erro-validacao');
                return;
            }
            idCadastro = r.dados.id;
            // SVG gerado pelo próprio servidor (só o desenho do QR Code).
            document.getElementById('qr').innerHTML = r.dados.qrSvg;
            document.getElementById('chave').textContent = r.dados.chave.replace(/(.{4})/g, '$1 ').trim();
            formIniciar.hidden = true;
            formConfirmar.hidden = false;
            feedback.hidden = true;
            codigo.focus();
        }).catch(function () {
            mostrar('Falha de conexão. Tente novamente.', 'erro-rede');
        }).finally(function () {
            document.getElementById('btn-iniciar').disabled = false;
        });
    });

    formConfirmar.addEventListener('submit', function (evento) {
        evento.preventDefault();
        if (!/^\d{6}$/.test(codigo.value)) {
            mostrar('Digite os 6 dígitos do código.', 'erro-validacao');
            return;
        }
        document.getElementById('btn-confirmar').disabled = true;
        enviar('/api/auth/autenticadores/confirmar', { id: idCadastro, codigo: codigo.value }).then(function (r) {
            if (r.ok) {
                mostrar('App autenticador cadastrado! Entrando...', 'sucesso');
                setTimeout(function () { window.location.replace('/configuracoes.html'); }, 800);
                return;
            }
            codigo.value = '';
            if (r.status === 410) {
                formConfirmar.hidden = true;
                formIniciar.hidden = false;
            }
            mostrar(r.dados.mensagem || 'Não foi possível confirmar.', 'erro-validacao');
        }).catch(function () {
            mostrar('Falha de conexão. Tente novamente.', 'erro-rede');
        }).finally(function () {
            document.getElementById('btn-confirmar').disabled = false;
        });
    });
})();
