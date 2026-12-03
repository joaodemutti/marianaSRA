# Bibliotecas de terceiros (servidas localmente)

Arquivos copiados sem alteração dos pacotes npm abaixo. Ficam versionados aqui
para que a aplicação não dependa de CDN nem de build de front-end.

| Pasta | Pacote | Arquivo de origem | Licença |
|---|---|---|---|
| `barcode-detector-3.2.5/` | [`barcode-detector`](https://www.npmjs.com/package/barcode-detector) 3.2.5 | `dist/iife/ponyfill.js` | MIT |
| `zxing-wasm-3.1.8/` | [`zxing-wasm`](https://www.npmjs.com/package/zxing-wasm) 3.1.8 | `dist/reader/zxing_reader.wasm` | MIT (motor [zxing-cpp](https://github.com/zxing-cpp/zxing-cpp), Apache-2.0) |

SHA-256 de `zxing_reader.wasm`:
`8451d7fe72f3d8e9ced56c7b6805e8bab88a0c218bfcd25c47c0a999e8188f3d`
(o mesmo valor está embutido em `ponyfill.js` como `ZXING_WASM_SHA256`).

Quem usa: `static/js/leitor-codigo-barras.js`. Ele carrega o `ponyfill.js` só
quando o navegador não tem a API nativa `BarcodeDetector` com os formatos
pedidos, e aponta o `.wasm` para esta pasta via `prepareZXingModule`. Sem isso,
a biblioteca buscaria o `.wasm` no jsDelivr.

## Como atualizar

1. Veja qual versão do `zxing-wasm` a nova versão do `barcode-detector` exige:
   `npm view barcode-detector@<versão> dependencies`
2. Baixe os pacotes (fora do projeto): `npm pack barcode-detector@<versão> zxing-wasm@<versão>`
3. Copie `dist/iife/ponyfill.js` e `dist/reader/zxing_reader.wasm` (com os `LICENSE`)
   para novas pastas com a versão no nome.
4. Confira se o SHA-256 do `.wasm` é o que aparece em `ponyfill.js`.
5. Atualize `CAMINHO_PONYFILL` e `CAMINHO_WASM` em `js/leitor-codigo-barras.js`
   e apague as pastas antigas.
