(() => {
  const ID = {"Providers":"Penyedia","Add provider":"Tambah penyedia","Agents":"Agen","Settings":"Pengaturan","Usage":"Pemakaian","Sessions":"Sesi","Library":"Pustaka","Routing":"Perutean","Gateway":"Gateway","Plugins":"Plugin","Models":"Model","Model":"Model","Save":"Simpan","Cancel":"Batal","Delete":"Hapus","Remove":"Hapus","Edit":"Ubah","Add":"Tambah","Close":"Tutup","Search":"Cari","Copy":"Salin","Copied":"Tersalin","Done":"Selesai","Back":"Kembali","Next":"Lanjut","Sign in":"Masuk","Sign out":"Keluar","Refresh":"Muat ulang","Name":"Nama","API key":"Kunci API","Language":"Bahasa","Theme":"Tema","Dark":"Gelap","Light":"Terang","System":"Sistem","Version":"Versi","Import":"Impor","Export":"Ekspor","Test":"Uji","Today":"Hari ini","Advanced":"Lanjutan","About":"Tentang","Retry":"Coba lagi","Loading…":"Memuat…"};
  let id = true;
  try { id = localStorage.getItem("suika-lang") !== "other"; } catch {}
  const skip = "script,style,code,pre,textarea";
  const fix = (s) => {
    s = s.replace(/\bmagpie\b(?![\/.\-_])/gi, "SuikaAlience");
    const k = s.trim();
    return id && Object.hasOwn(ID, k) ? s.replace(k, ID[k]) : s;
  };
  const apply = (root) => {
    const walk = document.createTreeWalker(root, NodeFilter.SHOW_TEXT | NodeFilter.SHOW_ELEMENT);
    for (let n = root; n; n = walk.nextNode()) {
      if (n.nodeType === 3) {
        if (!n.parentElement?.closest(skip)) { const v = fix(n.data); if (v !== n.data) n.data = v; }
      } else for (const a of ["title", "placeholder", "aria-label"]) {
        const old = n.getAttribute?.(a);
        if (old && fix(old) !== old) n.setAttribute(a, fix(old));
      }
    }
    const t = fix(document.title);
    if (t !== document.title) document.title = t;
  };
  new MutationObserver((list) => list.forEach((m) => m.type === "characterData" ? apply(m.target) : m.addedNodes.forEach(apply)))
    .observe(document.body, { childList: true, subtree: true, characterData: true });
  const b = document.createElement("button");
  b.id = "suika-lang";
  b.textContent = id ? "Bahasa: Indonesia" : "Language: original";
  b.onclick = () => { try { localStorage.setItem("suika-lang", id ? "other" : "id"); } catch {} location.reload(); };
  document.body.append(b);
  apply(document.body);
})();
