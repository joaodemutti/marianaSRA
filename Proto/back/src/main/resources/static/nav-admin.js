const ADMIN_NAV_ITEMS = [
    { href: "index.html", label: "Novo registro" },
    { href: "painel.html", label: "Painel" },
    { href: "relatorio.html", label: "Relatório" },
    { href: "importacao.html", label: "Importar Alunos" },
    { href: "backup.html", label: "Backup" },
    { href: "configuracoes.html", label: "Configurações" }
];

function renderizarNavAdmin() {
    const containers = document.querySelectorAll("[data-admin-nav]");
    if (!containers.length) return;

    const paginaAtual = window.location.pathname.split("/").pop() || "index.html";

    containers.forEach((nav) => {
        nav.innerHTML = "";
        ADMIN_NAV_ITEMS.forEach((item) => {
            const link = document.createElement("a");
            const ativo = paginaAtual === item.href;
            link.href = item.href;
            link.textContent = item.label;
            link.className = ativo ? "link-admin link-admin--ativo" : "link-admin";
            if (ativo) {
                link.setAttribute("aria-current", "page");
            }
            nav.appendChild(link);
        });

        const sair = document.createElement("button");
        sair.type = "button";
        sair.className = "link-admin link-admin--sair";
        sair.textContent = "Sair";
        sair.addEventListener("click", async () => {
            await fetch("/api/auth/logout", { method: "POST" }).catch(() => {});
            window.location.href = "index.html";
        });
        nav.appendChild(sair);
    });
}

// Sessão expirada no meio do uso: as APIs respondem 401; volta para o login.
const fetchOriginal = window.fetch.bind(window);
window.fetch = async (...args) => {
    const resposta = await fetchOriginal(...args);
    const url = String(args[0] instanceof Request ? args[0].url : args[0]);
    if (resposta.status === 401 && url.includes("/api/") && !url.includes("/api/auth/")) {
        const voltar = window.location.pathname + window.location.search;
        window.location.href = "/login.html?voltar=" + encodeURIComponent(voltar);
    }
    return resposta;
};

renderizarNavAdmin();
