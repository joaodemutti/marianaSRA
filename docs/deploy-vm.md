# Deploy numa VM (Oracle Cloud ou outra)

O app roda em Docker com o [Caddy](https://caddyserver.com/) na frente, que cuida do
HTTPS sozinho (certificado grátis do Let's Encrypt). HTTPS é obrigatório: sem ele a
câmera da tela de ponto não abre.

Arquivos: `docker-compose.yml`, `deploy/Caddyfile`, `.env.exemplo` e o workflow
`.github/workflows/deploy-vm.yml` (atualiza a VM a cada push na `main`).

## 1. Criar a VM

- Imagem: **Ubuntu** (22.04 ou 24.04).
- Forma: de preferência a **Ampere A1** (ARM) com toda a memória grátis. A micro de
  1 GB também roda, mas apertada (veja o passo 5).
- Guarde o **IP público** (em *Reserved public IP* ele não muda se a VM reiniciar).

## 2. Abrir as portas 80 e 443

Em dois lugares:

1. **No console da Oracle:** *Networking > Virtual Cloud Networks > (sua VCN) >
   Security Lists > Default* → *Add Ingress Rules*: origem `0.0.0.0/0`, TCP, portas
   `80` e `443` (e UDP `443`, opcional).
2. **Na própria VM** (as imagens Ubuntu da Oracle vêm com o firewall fechado):

```bash
sudo iptables -I INPUT 6 -m state --state NEW -p tcp --dport 80 -j ACCEPT
```

```bash
sudo iptables -I INPUT 6 -m state --state NEW -p tcp --dport 443 -j ACCEPT
```

```bash
sudo netfilter-persistent save
```

## 3. Nome (DNS) grátis

No [DuckDNS](https://www.duckdns.org/), entre com uma conta (GitHub/Google), crie um
subdomínio (ex.: `mariana-senai`) e coloque o IP público da VM. O endereço fica
`mariana-senai.duckdns.org`. Teste no seu computador: `ping mariana-senai.duckdns.org`
deve responder com o IP da VM.

## 4. Instalar o Docker

```bash
curl -fsSL https://get.docker.com | sudo sh
```

```bash
sudo usermod -aG docker $USER
```

Saia e entre de novo no SSH para o grupo valer.

## 5. Só na VM de 1 GB: memória de troca (swap)

A compilação do app (Maven) precisa de mais de 1 GB. Com 2 GB de swap ela passa:

```bash
sudo fallocate -l 2G /swapfile && sudo chmod 600 /swapfile && sudo mkswap /swapfile && sudo swapon /swapfile
```

```bash
echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab
```

E no `.env` use `APP_MEMORIA=600m`. Mantenha o banco no Neon (não use o banco local).

## 6. Baixar o projeto e configurar

```bash
git clone https://github.com/joaodemutti/marianaSRA.git && cd marianaSRA
```

```bash
cp .env.exemplo .env && nano .env
```

Preencha no `.env`:

- `DOMINIO`: o nome do passo 3.
- `SPRING_DATASOURCE_*`: os mesmos dados do Neon que estão no Render.
  Para o banco na própria VM: descomente `COMPOSE_PROFILES=banco-local`, use
  `SPRING_DATASOURCE_URL=jdbc:postgresql://db:5432/mariana` e escolha usuário e senha.
- `AUTH_SENHA`: a mesma senha mestra (12+ caracteres).
- `BREVO_API_KEY` (ou `RESEND_API_KEY`): se usar o backup por e-mail.

O `.env` não vai para o Git (está no `.gitignore`).

## 7. Subir

```bash
docker compose up -d --build
```

A primeira vez demora alguns minutos (compila o app). Acompanhe:

```bash
docker compose logs -f app
```

Abra `https://seu-dominio.duckdns.org`. O certificado sai sozinho no primeiro acesso.

## 8. Deploy automático a cada push na main (opcional)

Na VM, crie uma chave só para o GitHub e autorize-a:

```bash
ssh-keygen -t ed25519 -N "" -f ~/.ssh/github_deploy && cat ~/.ssh/github_deploy.pub >> ~/.ssh/authorized_keys
```

```bash
cat ~/.ssh/github_deploy
```

No GitHub: *Settings > Secrets and variables > Actions > New repository secret*:

| Segredo | Valor |
| --- | --- |
| `VM_HOST` | IP da VM (ou o domínio) |
| `VM_USUARIO` | `ubuntu` |
| `VM_CHAVE_SSH` | o conteúdo de `~/.ssh/github_deploy` (a chave privada) |
| `VM_PASTA` | opcional; padrão `marianaSRA` |

Sem `VM_HOST` o workflow só avisa e não faz nada. Também dá para rodar pelo botão
*Actions > Deploy na VM > Run workflow*. Atualização manual, na VM:

```bash
cd marianaSRA && git pull && docker compose up -d --build
```

## 9. Sair do Render

Com a VM funcionando, suspenda o serviço no Render (*Settings > Suspend*) e desative o
workflow *Acordar o Render (backup automático)* (*Actions > (o workflow) > ... > Disable workflow*). Dois
apps ligados no mesmo banco fariam o backup automático duas vezes.

- **Mesmo banco (Neon):** nada a migrar.
- **Banco novo na VM:** antes de suspender, faça um backup em *Backup* no site antigo e
  importe a planilha em *Importar Alunos* no novo (volta alunos, carteirinhas e
  registros). Os apps autenticadores precisam ser cadastrados de novo.

## Observações

- **VM grátis ociosa:** a Oracle pode recuperar VMs Always Free com uso muito baixo por 7
  dias. Mantenha os backups em planilha em dia.
- **Memória:** o Java usa até 70% de `APP_MEMORIA` (padrão 1 GB).
