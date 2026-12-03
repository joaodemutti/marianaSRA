// Tela de backup: status, backup manual (download + e-mail) e limpeza da nuvem.
(function () {
    'use strict';

    var botao = document.getElementById('btn-backup');
    var formBackup = document.getElementById('form-backup');
    var senhaBackup = document.getElementById('senha-backup');
    var feedback = document.getElementById('feedback-backup');
    var formApagar = document.getElementById('form-apagar');
    var lista = document.getElementById('lista-backups');
    var config = document.getElementById('st-config');
    var ultimoBackupId = null;

    var EMAIL = {
        enviado: 'Enviado',
        falhou: 'Falhou',
        nao_configurado: 'Não configurado'
    };
    var APAGADO = { nada: 'Nada', registros: 'Registros', tudo: 'Tudo' };

    function texto(el, valor) { el.textContent = valor; }

    function mostrar(mensagem, tipo) {
        feedback.textContent = mensagem;
        feedback.className = 'feedback feedback--' + tipo;
        feedback.hidden = false;
    }

    function item(textoItem, ok) {
        var li = document.createElement('li');
        li.className = ok ? 'ok' : 'pendente';
        li.textContent = (ok ? '✔ ' : '✖ ') + textoItem;
        return li;
    }

    function carregarStatus() {
        return fetch('/api/backup/status').then(function (r) { return r.json(); }).then(function (s) {
            texto(document.getElementById('st-alunos'), s.alunos);
            texto(document.getElementById('st-registros'), s.registros);
            texto(document.getElementById('st-antigo'), s.registroMaisAntigo || '—');

            config.innerHTML = '';
            config.appendChild(item(s.senhaArquivoConfigurada
                ? 'Planilha protegida pela senha das planilhas.'
                : 'Senha das planilhas não definida: defina em Configurações (com a senha mestra) para poder fazer backup.',
                s.senhaArquivoConfigurada));
            config.appendChild(item(s.emailConfigurado
                ? 'E-mail configurado: backups vão para ' + s.emailDestino + '.'
                : (s.chaveApiEmail
                    ? 'E-mail não configurado: defina o e-mail de destino em Configurações.'
                    : 'E-mail não configurado: falta a chave RESEND_API_KEY (ou BREVO_API_KEY) no Render e o e-mail em Configurações.'),
                s.emailConfigurado));
            config.appendChild(item(s.automaticoAtivo
                ? 'Backup automático a cada ' + s.intervaloDias + ' dias; depois do envio, registros com mais de '
                  + s.retencaoDias + ' dias são apagados da nuvem.'
                : 'Backup automático desligado (precisa do e-mail e da senha da planilha).',
                s.automaticoAtivo));

            lista.innerHTML = '';
            (s.historico || []).forEach(function (h) {
                var tr = document.createElement('tr');
                [h.geradoEm, h.tipo, h.alunos, h.registros,
                    (EMAIL[h.email] || h.email) + (h.emailErro ? ' — ' + h.emailErro : ''),
                    (APAGADO[h.apagado] || h.apagado) + (h.registrosApagados ? ' (' + h.registrosApagados + ' registros)' : '')
                ].forEach(function (valor) {
                    var td = document.createElement('td');
                    td.textContent = valor;
                    tr.appendChild(td);
                });
                lista.appendChild(tr);
            });
            if (!lista.children.length) {
                lista.innerHTML = '<tr><td colspan="6">Nenhum backup ainda.</td></tr>';
            }
        }).catch(function () {
            mostrar('Não foi possível carregar o status do backup.', 'erro-rede');
        });
    }

    function nomeDoArquivo(resposta) {
        var cd = resposta.headers.get('Content-Disposition') || '';
        var m = /filename="?([^";]+)"?/.exec(cd);
        return m ? m[1] : 'backup.xlsx';
    }

    formBackup.addEventListener('submit', function (evento) {
        evento.preventDefault();
        if (!senhaBackup.value) {
            mostrar('Digite a senha das planilhas para fazer o backup.', 'erro-validacao');
            senhaBackup.focus();
            return;
        }
        botao.disabled = true;
        formApagar.hidden = true;
        mostrar('Gerando o backup...', 'sucesso');
        fetch('/api/backup', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ senhaArquivo: senhaBackup.value })
        }).then(function (r) {
            if (!r.ok) {
                return r.json().catch(function () { return {}; }).then(function (dados) {
                    mostrar(dados.mensagem || 'Não foi possível gerar o backup.', 'erro-validacao');
                    if (r.status === 403) { senhaBackup.value = ''; senhaBackup.focus(); }
                });
            }
            senhaBackup.value = '';
            return r.blob().then(function (arquivo) {
                // Download pelo navegador
                var url = URL.createObjectURL(arquivo);
                var a = document.createElement('a');
                a.href = url;
                a.download = nomeDoArquivo(r);
                document.body.appendChild(a);
                a.click();
                a.remove();
                setTimeout(function () { URL.revokeObjectURL(url); }, 10000);

                ultimoBackupId = r.headers.get('X-Backup-Id');
                var emailStatus = r.headers.get('X-Backup-Email');
                var emailErro = decodeURIComponent(r.headers.get('X-Backup-Email-Erro') || '');
                var partes = ['Backup baixado: ' + r.headers.get('X-Backup-Alunos') + ' alunos e '
                    + r.headers.get('X-Backup-Registros') + ' registros.'];
                partes.push(r.headers.get('X-Backup-Criptografado') === 'true'
                    ? 'A planilha está protegida pela senha configurada.' : 'A planilha NÃO está protegida por senha.');
                if (emailStatus === 'enviado') partes.push('Cópia enviada por e-mail.');
                else if (emailStatus === 'falhou') partes.push('O e-mail falhou: ' + emailErro);
                else if (emailErro) partes.push(emailErro);
                mostrar(partes.join(' '), emailStatus === 'falhou' ? 'erro-rede' : 'sucesso');
                formApagar.hidden = false;
                formApagar.querySelector('input[value="nada"]').checked = true;
            });
        }).catch(function () {
            mostrar('Não foi possível gerar o backup.', 'erro-rede');
        }).finally(function () {
            botao.disabled = false;
            carregarStatus();
        });
    });

    formApagar.addEventListener('submit', function (evento) {
        evento.preventDefault();
        var escopo = formApagar.querySelector('input[name="escopo"]:checked').value;
        if (escopo === 'nada') {
            formApagar.hidden = true;
            mostrar('Os dados continuam na nuvem.', 'sucesso');
            return;
        }
        var aviso = escopo === 'tudo'
            ? 'Apagar TUDO da nuvem? O ponto só volta a funcionar depois de importar a planilha de novo.'
            : 'Apagar da nuvem os registros de ponto que estão no backup?';
        if (!window.confirm(aviso)) return;
        fetch('/api/backup/' + encodeURIComponent(ultimoBackupId) + '/apagar', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ escopo: escopo })
        }).then(function (r) {
            return r.json().then(function (dados) {
                if (!r.ok) {
                    mostrar(dados.mensagem || 'Não foi possível apagar.', 'erro-validacao');
                    return;
                }
                formApagar.hidden = true;
                mostrar(escopo === 'tudo'
                    ? 'Todos os dados foram apagados da nuvem.'
                    : dados.registrosApagados + ' registros de ponto apagados da nuvem.', 'sucesso');
            });
        }).catch(function () {
            mostrar('Falha de conexão ao apagar.', 'erro-rede');
        }).finally(carregarStatus);
    });

    carregarStatus();
})();
