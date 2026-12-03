// Login da administração: senha + código do app autenticador.
(function () {
    'use strict';

    var form = document.getElementById('formulario-login');
    var senha = document.getElementById('senha');
    var codigo = document.getElementById('codigo');
    var botao = document.getElementById('btn-entrar');
    var feedback = document.getElementById('feedback-login');

    // Só destinos internos (evita redirecionar para outro site).
    function destino() {
        var voltar = new URLSearchParams(window.location.search).get('voltar') || '';
        return /^\/(?!\/)[^\\]*$/.test(voltar) ? voltar : '/relatorio.html';
    }

    function mostrar(texto, tipo) {
        feedback.textContent = texto;
        feedback.className = 'feedback feedback--' + tipo;
        feedback.hidden = false;
    }

    // Já logado? vai direto.
    fetch('/api/auth/sessao').then(function (r) { return r.json(); }).then(function (s) {
        if (s.autenticado) window.location.replace(destino());
        else if (!s.configurado) mostrar('A senha mestra ainda não foi configurada no servidor (AUTH_SENHA).', 'erro-validacao');
        else if (!s.existeAutenticador) mostrar('Nenhum app autenticador cadastrado ainda. Use o link abaixo para cadastrar o primeiro.', 'erro-validacao');
    }).catch(function () {});

    codigo.addEventListener('input', function () {
        codigo.value = codigo.value.replace(/\D/g, '').slice(0, 6);
    });

    form.addEventListener('submit', function (evento) {
        evento.preventDefault();
        if (!senha.value || !/^\d{6}$/.test(codigo.value)) {
            mostrar('Informe a senha e os 6 dígitos do código.', 'erro-validacao');
            return;
        }
        botao.disabled = true;
        fetch('/api/auth/login', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ senha: senha.value, codigo: codigo.value })
        }).then(function (r) {
            return r.json().catch(function () { return {}; }).then(function (dados) {
                if (r.ok) {
                    window.location.replace(destino());
                    return;
                }
                codigo.value = '';
                mostrar(dados.mensagem || 'Não foi possível entrar.', 'erro-validacao');
                codigo.focus();
            });
        }).catch(function () {
            mostrar('Falha de conexão. Tente novamente.', 'erro-rede');
        }).finally(function () {
            botao.disabled = false;
        });
    });
})();
