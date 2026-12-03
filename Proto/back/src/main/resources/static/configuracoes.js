// Configurações: apps autenticadores e backup (senha das planilhas, e-mails, prazos).
(function () {
    'use strict';

    var lista = document.getElementById('lista-autenticadores');
    var form = document.getElementById('form-config');
    var campos = {
        senha: document.getElementById('senha-arquivo'),
        destino: document.getElementById('email-destino'),
        remetente: document.getElementById('email-remetente'),
        retencao: document.getElementById('retencao'),
        intervalo: document.getElementById('intervalo')
    };

    function mostrar(id, texto, tipo) {
        var el = document.getElementById(id);
        el.textContent = texto;
        el.className = 'feedback feedback--' + tipo;
        el.hidden = false;
    }

    function dataHora(iso) {
        if (!iso) return '—';
        return new Date(iso).toLocaleString('pt-BR', { dateStyle: 'short', timeStyle: 'short' });
    }

    function preencher(c) {
        var ajudaSenha = document.getElementById('ajuda-senha');
        if (c.senhaArquivoIlegivel) {
            ajudaSenha.textContent = 'A senha salva não pode mais ser lida (a senha mestra mudou). Defina de novo.';
        } else if (c.senhaArquivoConfigurada) {
            ajudaSenha.textContent = 'Configurada. Deixe em branco para manter; ao trocar, os backups antigos continuam com a senha antiga.';
        } else {
            ajudaSenha.textContent = 'Não configurada: as planilhas saem sem senha e não vão por e-mail. Mínimo de 8 caracteres.';
        }
        document.getElementById('ajuda-chave').textContent = c.chaveApiEmail
            ? 'Envio pela ' + c.provedorEmail + ' (chave configurada no Render).'
                + (c.provedorEmail === 'Resend' ? ' Sem domínio próprio, a Resend só entrega no e-mail da sua conta Resend.' : '')
            : 'Falta a chave RESEND_API_KEY ou BREVO_API_KEY no Render (credencial do serviço de e-mail; não fica no banco).';
        campos.senha.value = '';
        campos.destino.value = c.emailDestino || '';
        campos.remetente.value = c.emailRemetente || '';
        campos.retencao.value = c.retencaoDias;
        campos.intervalo.value = c.intervaloDias;

        lista.innerHTML = '';
        (c.autenticadores || []).forEach(function (a) {
            var tr = document.createElement('tr');
            var nome = a.nome + (a.id === c.autenticadorAtual ? ' (você)' : '') + (a.legivel ? '' : ' — inválido, cadastre de novo');
            [nome, dataHora(a.criadoEm), dataHora(a.ultimoUso)].forEach(function (v) {
                var td = document.createElement('td');
                td.textContent = v;
                tr.appendChild(td);
            });
            var acao = document.createElement('td');
            var botao = document.createElement('button');
            botao.type = 'button';
            botao.className = 'btn-link';
            botao.textContent = 'Remover';
            botao.addEventListener('click', function () { remover(a, a.id === c.autenticadorAtual); });
            acao.appendChild(botao);
            tr.appendChild(acao);
            lista.appendChild(tr);
        });
    }

    function carregar() {
        return fetch('/api/configuracoes').then(function (r) { return r.json(); }).then(preencher)
            .catch(function () { mostrar('feedback-config', 'Não foi possível carregar as configurações.', 'erro-rede'); });
    }

    function remover(a, eVoce) {
        var aviso = eVoce
            ? 'Remover "' + a.nome + '"? É o app que você está usando: você sairá da administração.'
            : 'Remover "' + a.nome + '"? Quem usa este app perde o acesso.';
        if (!window.confirm(aviso)) return;
        fetch('/api/configuracoes/autenticadores/' + encodeURIComponent(a.id), { method: 'DELETE' }).then(function (r) {
            if (!r.ok) throw new Error();
            if (eVoce) { window.location.href = 'login.html'; return; }
            mostrar('feedback-autenticadores', '"' + a.nome + '" removido.', 'sucesso');
            carregar();
        }).catch(function () {
            mostrar('feedback-autenticadores', 'Não foi possível remover.', 'erro-rede');
        });
    }

    form.addEventListener('submit', function (evento) {
        evento.preventDefault();
        var dados = {
            emailDestino: campos.destino.value.trim(),
            emailRemetente: campos.remetente.value.trim(),
            retencaoDias: campos.retencao.value,
            intervaloDias: campos.intervalo.value
        };
        if (campos.senha.value) dados.senhaArquivo = campos.senha.value;
        fetch('/api/configuracoes', {
            method: 'PUT',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify(dados)
        }).then(function (r) {
            return r.json().then(function (c) {
                if (!r.ok) {
                    mostrar('feedback-config', c.mensagem || 'Não foi possível salvar.', 'erro-validacao');
                    return;
                }
                preencher(c);
                mostrar('feedback-config', 'Configurações salvas.', 'sucesso');
            });
        }).catch(function () {
            mostrar('feedback-config', 'Falha de conexão ao salvar.', 'erro-rede');
        });
    });

    carregar();
})();
