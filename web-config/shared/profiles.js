/*
 * ClackpadProfiles — profile CRUD engine shared by web-config/index.html and
 * web-config/studio.html.
 *
 * Ported verbatim (behavior-preserving) from index.html's old inline
 * <script> block: STORE_KEY, loadStore()/saveStore(), the profile-store
 * init/backfill logic, activeProfile()/uid(), and the five CRUD handler
 * bodies (New/Duplicate/Delete/Rename/Switch), refactored into named,
 * callable functions instead of anonymous click-handler closures.
 *
 * Plain global-namespace script (no ES module syntax) so it works from a
 * bare static file server with a simple <script src> include — no build
 * step, no bundler, no module MIME-type requirements.
 *
 * renderProfileSelect() is DOM-specific and stays page-local in both
 * index.html and studio.html; both call ClackpadProfiles.getStore() /
 * .activeProfile() instead of touching a page-local `store` variable.
 */
window.ClackpadProfiles = (function(){
  const STORE_KEY = 'clackpad_webconfig_profiles_v1';
  const COLLAPSED_KEY = 'clackpad_webconfig_collapsed';
  let store = null;

  function defaultsObject(settings){
    const d = {};
    for (const s of settings) d[s.key] = s.def;
    return d;
  }

  function loadStore(){
    try{
      const raw = localStorage.getItem(STORE_KEY);
      if(!raw) return null;
      const parsed = JSON.parse(raw);
      if(parsed && typeof parsed==='object' && parsed.profiles) return parsed;
    }catch(e){}
    return null;
  }

  function saveStore(){
    try{
      localStorage.setItem(STORE_KEY, JSON.stringify(store));
      return true;
    }catch(e){
      // Verbatim behavior from index.html's original inline saveStore(): surfaces
      // a toast on the includer page. `showToast` is intentionally an unqualified
      // reference — both index.html and studio.html define a page-local global
      // showToast(msg,cls), and this plain (non-module) script shares their
      // global scope, so it resolves to whichever page included this file. If a
      // future includer doesn't define one, this is guarded so it still degrades
      // to just returning false instead of throwing.
      if (typeof showToast === 'function') showToast('Could not save to this browser\'s storage.', 'err');
      return false;
    }
  }

  function initStore(settings){
    store = loadStore();
    if (!store || !Array.isArray(store.profiles) || store.profiles.length===0){
      store = { activeId:'p1', profiles:[{id:'p1', name:'Default', values: defaultsObject(settings)}] };
    }
    // make sure every profile has every known key (fills gaps for older
    // saves / new settings added since the profile was created)
    for (const p of store.profiles) p.values = Object.assign(defaultsObject(settings), p.values);
    if (!store.profiles.find(p=>p.id===store.activeId)) store.activeId = store.profiles[0].id;
    saveStore();
    return store;
  }

  function getStore(){ return store; }

  function uid(){
    return 'p' + Math.random().toString(36).slice(2,10);
  }

  function activeProfile(){
    return store.profiles.find(p=>p.id===store.activeId) || store.profiles[0];
  }

  function newProfile(settings){
    const p = { id: uid(), name: 'New Profile', values: defaultsObject(settings) };
    store.profiles.push(p);
    store.activeId = p.id;
    saveStore();
    return p;
  }

  function duplicateProfile(){
    const src = activeProfile();
    const p = { id: uid(), name: src.name + ' Copy', values: Object.assign({}, src.values) };
    store.profiles.push(p);
    store.activeId = p.id;
    saveStore();
    return p;
  }

  function deleteProfile(){
    if (store.profiles.length<=1) return false;
    store.profiles = store.profiles.filter(p=>p.id!==store.activeId);
    store.activeId = store.profiles[0].id;
    saveStore();
    return true;
  }

  function renameProfile(name){
    activeProfile().name = name || 'Untitled';
    saveStore();
  }

  function switchProfile(id){
    store.activeId = id;
    saveStore();
  }

  return {
    STORE_KEY, COLLAPSED_KEY, defaultsObject, loadStore, saveStore, initStore, getStore,
    uid, activeProfile, newProfile, duplicateProfile, deleteProfile, renameProfile, switchProfile
  };
})();
