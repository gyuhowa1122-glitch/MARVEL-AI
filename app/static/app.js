let chatId = null, busy = false, aborter = null, openGen = 0, chatsGen = 0;
const welcomeHtml = document.querySelector('#welcome')?.outerHTML || '';
const $ = s => document.querySelector(s);
const messages = $('#messages');

function esc(t){const d=document.createElement('div');d.textContent=t == null ? '' : String(t);return d.innerHTML}
function escAttr(t){return esc(t).replace(/"/g,'&quot;').replace(/'/g,'&#39;')}
function cleanMd(t){
  return String(t == null ? '' : t)
    .replace(/```[a-zA-Z0-9]*\n?/g,'')
    .replace(/\[([^\]]+)\]\(https?:\/\/[^)]+\)/g,'$1')
    .replace(/`/g,'')
    .replace(/^#{1,6}\s*/gm,'')
    .replace(/^>\s?/gm,'')
    .replace(/\*\*/g,'').replace(/__/g,'').replace(/~~/g,'').replace(/==/g,'')
    .replace(/\[\d+(,\s*\d+)*\]/g,'')
    .replace(/\n{3,}/g,'\n\n').trim();
}
function md(t){ return esc(cleanMd(t)); }
function addMsg(role, text){
  $('#welcome')?.remove();
  const div = document.createElement('div');
  div.className = 'msg ' + role;
  div.innerHTML = role === 'assistant' ? md(text) : esc(text);
  messages.appendChild(div);
  messages.scrollTop = messages.scrollHeight;
  return div;
}
function addSources(div, sources){
  // ネット検索を使った回答だけ、小さなソースタブを出す（Android版と同期）
  const web = (Array.isArray(sources) ? sources : []).filter(s => s && /^https?:\/\//.test(s.url || ''));
  if(!web.length || div.querySelector('.source-tab')) return;
  const det = document.createElement('details');
  det.className = 'source-tab';
  det.innerHTML = `<summary>ソース（${web.length}件）</summary>` + web.map(s =>
    `<div class="source-item"><a href="${escAttr(s.url)}" target="_blank" rel="noopener noreferrer">${esc(s.title || s.url)}</a>`
    + (s.snippet ? `<div>${esc(s.snippet)}</div>` : '')
    + `<div class="source-url">${esc(s.url)}</div></div>`).join('');
  div.appendChild(det);
}
async function loadChats(){
  const gen = ++chatsGen;
  let chats = [];
  try{
    const resp = await fetch('/api/chats');
    if(!resp.ok) throw new Error('HTTP ' + resp.status);
    const data = await resp.json();
    chats = Array.isArray(data?.chats) ? data.chats.filter(c => c && Number.isFinite(+c.id)) : [];
  }catch(e){ if(gen === chatsGen) $('#chat-list').textContent = 'チャット一覧を読み込めませんでした'; return; }
  if(gen !== chatsGen) return; // 古い一覧取得が新しい表示を上書きしない
  $('#chat-list').innerHTML = chats.map(c =>
    `<div class="chat-item ${c.id===chatId?'active':''}" data-id="${c.id}" role="button" tabindex="0">
       <span>${esc(c.title||'チャット')}</span>
       <button class="del" data-del="${c.id}" aria-label="チャットを削除">✕</button></div>`).join('');
  document.querySelectorAll('.chat-item').forEach(el => {
    el.onclick = e => {
      if(e.target.dataset.del) return;
      openChat(+el.dataset.id);
    };
    el.onkeydown = e => {
      if(e.target.dataset.del) return; // 削除ボタンのEnterでチャットを開かない
      if(e.key === 'Enter' || e.key === ' '){ e.preventDefault(); openChat(+el.dataset.id); }
    };
  });
  document.querySelectorAll('[data-del]').forEach(b => b.onclick = async () => {
    if(busy || !confirm('このチャットを削除しますか？')) return;
    try{
      const resp = await fetch('/api/chats/' + b.dataset.del, {method:'DELETE'});
      if(!resp.ok) throw new Error('HTTP ' + resp.status);
    }catch(e){ alert('削除できませんでした'); return; }
    if(+b.dataset.del === chatId){ chatId = null; messages.innerHTML = welcomeHtml; bindExamples(); }
    loadChats();
  });
}
async function openChat(id){
  if(busy) return;
  const gen = ++openGen;
  let ms = [];
  try{
    const resp = await fetch(`/api/chats/${id}/messages`);
    if(!resp.ok) throw new Error('HTTP ' + resp.status);
    const data = await resp.json();
    ms = Array.isArray(data?.messages) ? data.messages.filter(m => m && typeof m.content === 'string') : [];
  }catch(e){ if(gen === openGen) alert('チャットを読み込めませんでした'); return; }
  if(gen !== openGen) return;
  chatId = id;
  messages.innerHTML = '';
  ms.forEach(m => {
    const div = addMsg(m.role, m.content);
    div.dataset.text = m.content;
    if(m.role === 'assistant'){
      try{ addSources(div, JSON.parse(m.sources||'[]')); }catch(e){}
      addRegen(div);
    }
  });
  $('#sidebar').classList.remove('open');
  loadChats();
}
function addCopy(div){
  if(div.querySelector('.copy')) return;
  const c = document.createElement('button');
  c.className = 'regen copy'; c.textContent = 'コピー';
  c.onclick = () => navigator.clipboard?.writeText(cleanMd(div.dataset.text || div.innerText));
  div.appendChild(c);
}
function addRegen(div){
  // 再生成は最新回答だけ、コピーは全回答に残す
  document.querySelectorAll('.regen:not(.copy)').forEach(el => el.remove());
  addCopy(div);
  if(chatId == null) return; // 未保存チャットでは再生成先が無い
  const b = document.createElement('button');
  b.className = 'regen'; b.textContent = '↻ 再生成';
  b.onclick = () => send(null, true, div);
  div.appendChild(b);
}
async function send(text, regenerate=false, oldDiv=null){
  if(busy) return;
  openGen++;
  if(regenerate && oldDiv) oldDiv.remove();
  busy = true; $('#send').textContent = '■ 停止';
  if(!regenerate) addMsg('user', text);
  const div = addMsg('assistant', '考え中…');
  let answer = '', sources = [];
  try{
    aborter = new AbortController();
    const resp = await fetch(regenerate ? '/api/chat/regenerate' : '/api/chat', {
      method:'POST', headers:{'Content-Type':'application/json'},
      signal: aborter.signal,
      body: JSON.stringify({chat_id: chatId, message: text})});
    if(!resp.ok || !resp.body){
      let detail = 'HTTP ' + resp.status;
      try{ detail = (await resp.json()).error || detail; }catch(e){}
      throw new Error(detail);
    }
    const reader = resp.body.getReader(), dec = new TextDecoder();
    let buf = '';
    while(true){
      const {done, value} = await reader.read();
      if(done) break;
      buf += dec.decode(value, {stream:true});
      const parts = buf.split('\n\n'); buf = parts.pop();
      for(const part of parts){
        const ev = part.match(/^event: (.+)$/m)?.[1];
        const data = part.match(/^data: (.+)$/m)?.[1];
        if(!data) continue;
        let obj;
        try{ obj = JSON.parse(data); }catch(e){ continue; }
        if(!obj || typeof obj !== 'object') continue;
        if(ev === 'meta'){ if(Number.isFinite(+obj.chat_id)) chatId = +obj.chat_id; sources = Array.isArray(obj.sources) ? obj.sources : []; }
        if(ev === 'web_sources'){ sources = Array.isArray(obj.sources) ? obj.sources : []; }
        if(ev === 'status' && typeof obj.text === 'string' && !answer){ div.textContent = obj.text; }
        if(ev === 'reset'){ answer = ''; div.innerHTML = ''; }
        if(ev === 'token' && typeof obj.text === 'string'){ answer += obj.text; div.innerHTML = md(answer); messages.scrollTop = messages.scrollHeight; }
        if(ev === 'error'){ answer += '\n⚠ ' + String(obj.error || '不明なエラー'); div.innerHTML = md(answer); }
      }
    }
  }catch(e){
    if(e.name === 'AbortError'){ if(answer) div.innerHTML = md(answer); else div.textContent = '中止しました'; }
    else div.textContent = '通信エラー: ' + e.message;
  }
  if(!answer.trim() && !div.textContent.trim()) div.textContent = '空の応答だった。もう一度試してね。';
  div.dataset.text = answer;
  addSources(div, sources);
  addRegen(div);
  busy = false; aborter = null; $('#send').textContent = '送信';
  loadChats();
}
$('#input-form').onsubmit = e => {
  e.preventDefault();
  if(busy){ aborter?.abort(); return; }
  const t = $('#input').value.trim();
  if(!t) return;
  $('#input').value = ''; resizeInput();
  send(t);
};
const inputEl = $('#input');
function resizeInput(){ inputEl.style.height = 'auto'; inputEl.style.height = Math.min(inputEl.scrollHeight, 160) + 'px'; }
inputEl.addEventListener('input', resizeInput);
$('#input').onkeydown = e => {
  if(e.key === 'Enter' && !e.shiftKey && !e.isComposing){
    e.preventDefault(); $('#input-form').requestSubmit();
  }
};
function bindExamples(){ document.querySelectorAll('.examples button').forEach(b => b.onclick = () => send(b.textContent)); }
$('#new-chat').onclick = () => { if(busy) return; openGen++; chatId = null; messages.innerHTML = welcomeHtml;
  bindExamples(); $('#sidebar').classList.remove('open'); loadChats(); $('#input').focus(); };
$('#menu').onclick = () => $('#sidebar').classList.toggle('open');
bindExamples();
fetch('/api/health').then(r=>r.json()).then(h => { if(h?.provider) $('#provider').textContent = 'AI: ' + h.provider; }).catch(()=>{});
fetch('/api/stats').then(r=>r.json()).then(data => {
  const stats = Array.isArray(data?.stats) ? data.stats.filter(s => s && s.universe && Number.isFinite(+s.c)) : [];
  if(!stats.length) return;
  const total = stats.reduce((a,s)=>a+s.c,0);
  $('#stats').textContent = `知識ベース: ${total}件\n` +
    [...new Set(stats.map(s=>s.universe))].map(u =>
      `${u}: ${stats.filter(s=>s.universe===u).reduce((a,s)=>a+s.c,0)}件`).join('\n');
}).catch(()=>{});
loadChats();

let kbTimer = null, kbGen = 0;
$('#kb-search')?.addEventListener('input', e => {
  clearTimeout(kbTimer);
  const q = e.target.value.trim();
  const box = $('#kb-results');
  const gen = ++kbGen;
  if(!q){ box.innerHTML = ''; return; }
  kbTimer = setTimeout(async () => {
    try{
      const resp = await fetch('/api/search', {method:'POST',
        headers:{'Content-Type':'application/json'}, body: JSON.stringify({query:q})});
      if(!resp.ok) throw new Error('HTTP ' + resp.status);
      const data = await resp.json();
      if(gen !== kbGen) return;
      const results = Array.isArray(data?.results) ? data.results : [];
      box.innerHTML = results.length ? '' : '<div class="kb-item">見つかりませんでした</div>';
      results.forEach(r => {
        const b = document.createElement('button');
        b.className = 'kb-item';
        b.innerHTML = esc(r.title) + '<small>' + esc(r.universe) + '・' + esc(r.kind) + '</small>';
        b.title = r.body || '';
        b.onclick = () => { if(busy) return; $('#sidebar').classList.remove('open'); send(r.title + 'について教えて'); };
        box.appendChild(b);
      });
    }catch(err){ if(gen === kbGen) box.innerHTML = '<div class="kb-item">検索できませんでした</div>'; }
  }, 250);
});
