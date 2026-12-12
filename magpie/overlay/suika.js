(() => {
  const ID = {"Providers":"Penyedia","Add provider":"Tambah penyedia","Agents":"Agen","Settings":"Pengaturan","Usage":"Pemakaian","Sessions":"Sesi","Library":"Pustaka","Routing":"Perutean","Gateway":"Gateway","Plugins":"Plugin","Models":"Model","Model":"Model","Save":"Simpan","Cancel":"Batal","Delete":"Hapus","Remove":"Hapus","Edit":"Ubah","Add":"Tambah","Close":"Tutup","Search":"Cari","Copy":"Salin","Copied":"Tersalin","Done":"Selesai","Back":"Kembali","Next":"Lanjut","Sign in":"Masuk","Sign out":"Keluar","Refresh":"Muat ulang","Name":"Nama","API key":"Kunci API","Language":"Bahasa","Theme":"Tema","Dark":"Gelap","Light":"Terang","System":"Sistem","Version":"Versi","Import":"Impor","Export":"Ekspor","Test":"Uji","Today":"Hari ini","Advanced":"Lanjutan","About":"Tentang","Retry":"Coba lagi","Loading…":"Memuat…"};
  let id = true;
  try { id = localStorage.getItem("suika-lang") !== "other"; } catch {}
  const skip = "script,style,code,pre,textarea";
  Object.assign(ID, {"Add your first provider": "Tambahkan penyedia pertama", "Find a provider": "Cari penyedia", "Custom provider": "Penyedia sendiri", "Import…": "Impor…", "Subscriptions": "Langganan", "sign in, no key": "masuk akun, tanpa kunci", "Ban risk": "Risiko diblokir", "More in Plugins": "Lainnya di Plugin", "Vendors": "Vendor", "the makers' own APIs": "API resmi pembuatnya", "No agents found": "Agen tidak ditemukan", "More": "Lainnya", "Installer": "Pemasang", "Install Claude Code, Codex, Gemini CLI, OpenCode… and SuikaAlience will list them here.": "Pasang Claude Code, Codex, Gemini CLI, OpenCode… lalu SuikaAlience menampilkannya di sini.", "No Node.js was found here, and no npm, pnpm, yarn or bun either: install Node.js from nodejs.org (npm comes with it), then run one of the commands below in a terminal: SuikaAlience lists the agent here once it is installed.": "Node.js, npm, pnpm, yarn, dan bun tidak ditemukan. Pasang Node.js dari nodejs.org (sudah termasuk npm), lalu jalankan salah satu perintah di bawah lewat terminal. Agen akan muncul di sini setelah terpasang."});
  const fix = (s) => {
    s = s.replace(/\bmagpie\b(?![\/.\-_])/gi, "SuikaAlience");
    let k = s.trim().replace(/\s+/g, " ").replace(/\u2019/g, "'");
    if (k === "ChatGPT") return s.replace(k, "ChatGPT · Codex"); // the same sign-in serves Codex
    if (!id) return s;
    const another = k.match(/^Install another agent \((\d+)\)$/);
    if (another) return "Pasang agen lain (" + another[1] + ")";
    return Object.hasOwn(ID, k) ? s.replace(s.trim(), ID[k]) : s;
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
  // The language switch lives in Settings, under the console's own "Language" row.
  const place = () => {
    if (document.getElementById("suika-lang")) return;
    const label = [...document.querySelectorAll("body *")].find((e) =>
      !e.closest("nav, select, button, " + skip) && !e.children.length && /^(Language|Bahasa)$/.test(e.textContent.trim()));
    if (!label) return;
    const row = label.closest('[class*="row"]') || label.parentElement;
    const own = document.createElement("div");
    own.id = "suika-lang";
    own.append("Bahasa Indonesia");
    const box = document.createElement("input");
    box.type = "checkbox";
    box.checked = id;
    box.onchange = () => { try { localStorage.setItem("suika-lang", box.checked ? "id" : "other"); } catch {} location.reload(); };
    own.append(box);
    row.after(own);
  };
  new MutationObserver((list) => {
    list.forEach((m) => m.type === "characterData" ? apply(m.target) : m.addedNodes.forEach(apply));
    place();
  }).observe(document.body, { childList: true, subtree: true, characterData: true });
  apply(document.body);
  place();
})();
