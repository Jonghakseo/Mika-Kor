// 사용: node jstokens.js <file.js>  → 주석과 공백을 뺀 토큰 열을 한 줄에 하나씩 출력한다(TypeScript 파서 사용).
// typescript 모듈은 NODE_PATH로 찾는다(예: NODE_PATH=$(npm root -g) 와 npm i -g typescript).
let ts;
try {
  ts = require('typescript');
} catch (e) {
  console.error('typescript module not found: install it (npm i -g typescript) and set NODE_PATH=$(npm root -g)');
  process.exit(2);
}
const fs = require('fs');
const text = fs.readFileSync(process.argv[2], 'utf8');
const sf = ts.createSourceFile('x.js', text, ts.ScriptTarget.Latest, true, ts.ScriptKind.JS);
const out = [];
function walk(n) {
  // 문서 주석(/** */)은 TypeScript가 JSDoc 노드로 만든다. 주석이므로 비교에서 뺀다
  if (n.kind >= ts.SyntaxKind.FirstJSDocNode && n.kind <= ts.SyntaxKind.LastJSDocNode) return;
  const kids = n.getChildren(sf);
  if (kids.length === 0) { const t = n.getText(sf); if (t) out.push(t); return; }
  kids.forEach(walk);
}
walk(sf);
process.stdout.write(out.join('\n') + '\n');
if (sf.parseDiagnostics && sf.parseDiagnostics.length) { console.error('PARSE-ERRORS ' + sf.parseDiagnostics.length); }
