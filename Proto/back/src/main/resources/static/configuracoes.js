// Configurações: apps autenticadores e backup (senha das planilhas, e-mails, prazos).
(function () {
    'use strict';

    var lista = document.getElementById('lista-autenticadores');
    var form = document.getElementById('form-config');
    var formSenha = document.getElementById('form-senha-planilhas');
    var grupoRemetente = document.getElementById('grupo-remetente');
    var campos = {
        remetente: document.getElementById('email-remetente'),
        destino: document.getElementById('email-destino'),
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
            ajudaSenha.textContent = 'Configurada. Ela é pedida para fazer backup e protege os arquivos. Ao trocar, os backups antigos continuam abrindo só com a senha antiga.';
        } else {
            ajudaSenha.textContent = 'Não configurada: defina para poder fazer backup. Trocar exige a senha mestra.';
        }
        document.getElementById('ajuda-chave').textContent = c.chaveApiEmail
            ? 'Envio pela ' + c.provedorEmail + ' (chave configurada no Render).'
                + (c.provedorEmail === 'Resend'
                    ? ' Sem domínio próprio, a Resend só entrega no e-mail da sua conta Resend. Para mandar a qualquer e-mail, use a Brevo.'
                    : '')
            : 'Falta a chave RESEND_API_KEY ou BREVO_API_KEY no Render (credencial do serviço de e-mail; não fica no banco).';
        // Remetente só faz sentido na Brevo (precisa ser verificado lá).
        grupoRemetente.hidden = c.provedorEmail !== 'Brevo';
        campos.remetente.value = c.emailRemetente || '';
        campos.destino.value = c.emailDestino || '';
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
        var mestra = document.getElementById('senha-mestra-config');
        if (!mestra.value) {
            mostrar('feedback-config', 'Digite a senha mestra para salvar.', 'erro-validacao');
            mestra.focus();
            return;
        }
        var dados = {
            senhaMestra: mestra.value,
            emailDestino: campos.destino.value.trim(),
            emailRemetente: grupoRemetente.hidden ? undefined : campos.remetente.value.trim(),
            retencaoDias: campos.retencao.value,
            intervaloDias: campos.intervalo.value
        };
        fetch('/api/configuracoes', {
            method: 'PUT',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify(dados)
        }).then(function (r) {
            return r.json().then(function (c) {
                mestra.value = '';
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

    formSenha.addEventListener('submit', function (evento) {
        evento.preventDefault();
        var mestra = document.getElementById('senha-mestra');
        var nova = document.getElementById('nova-senha-arquivo');
        var confirma = document.getElementById('confirma-senha-arquivo');
        if (!mestra.value || !nova.value) {
            mostrar('feedback-senha', 'Preencha a senha mestra e a nova senha.', 'erro-validacao');
            return;
        }
        if (nova.value !== confirma.value) {
            mostrar('feedback-senha', 'As duas senhas novas não são iguais.', 'erro-validacao');
            return;
        }
        fetch('/api/configuracoes/senha-planilhas', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ senhaMestra: mestra.value, novaSenha: nova.value })
        }).then(function (r) {
            return r.json().catch(function () { return {}; }).then(function (dados) {
                mestra.value = '';
                if (!r.ok) {
                    mostrar('feedback-senha', dados.mensagem || 'Não foi possível trocar a senha.', 'erro-validacao');
                    return;
                }
                nova.value = '';
                confirma.value = '';
                mostrar('feedback-senha', 'Senha das planilhas trocada.', 'sucesso');
                carregar();
            });
        }).catch(function () {
            mostrar('feedback-senha', 'Falha de conexão.', 'erro-rede');
        });
    });

    carregar();
})();
