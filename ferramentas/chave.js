// node ferramentas/chave.js criar            (uma única vez)
// node ferramentas/chave.js dar ID DIAS      (gera o código de um cliente)
const c = require('crypto'), fs = require('fs'), path = require('path');
const privada = path.join(process.env.HOME, 'autosistema-chave.pem');
const publica = path.join(__dirname, '../app/src/main/assets/chave_publica.txt');
const [cmd, id, dias] = process.argv.slice(2);
if (cmd === 'criar') {
  if (!fs.existsSync(privada)) {
    const k = c.generateKeyPairSync('ec', { namedCurve: 'prime256v1' });
    fs.writeFileSync(privada, k.privateKey.export({ type: 'pkcs8', format: 'pem' }), { mode: 0o600 });
  }
  const pub = c.createPublicKey(fs.readFileSync(privada)).export({ type: 'spki', format: 'der' });
  fs.writeFileSync(publica, pub.toString('base64'));
  console.log('Pronto. Guarde uma cópia de ' + privada);
} else if (cmd === 'dar' && id && Number(dias) > 0) {
  const d = new Date(Date.now() + Number(dias) * 86400000);
  const fim = [d.getFullYear(), d.getMonth() + 1, d.getDate()].map(n => String(n).padStart(2, '0')).join('');
  const s = c.sign('sha256', Buffer.from(id + '|' + fim), fs.readFileSync(privada));
  console.log('Válido até ' + fim + ':\n\nAS1.' + fim + '.' + s.toString('base64url'));
} else console.log('Uso: chave.js criar | chave.js dar ID DIAS');
