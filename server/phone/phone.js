/* Office phone (WebRTC audio) shared by the web panel and the Android app's call screen.
   Signalling goes through /api/phone/* (long-poll inbox); media is peer-to-peer or relayed by the office TURN server.
   Usage: const line = new PhoneLine({base, token, onIncoming, onState}); line.listen(); line.dial(ext) / line.answer(callId) / line.hangup() */
(function(){
  class PhoneLine {
    constructor(o){ this.base=o.base||''; this.token=o.token; this.onIncoming=o.onIncoming||(()=>{}); this.onState=o.onState||(()=>{});
      this.seq=0; this.call=null; this.pc=null; this.stream=null; this.pending=[]; this.offer=null; this.stopped=false; this.listening=false; this.audio=null; }
    async api(method, path, body){
      const r = await fetch(this.base+'/api/phone'+path,{method, headers:{'Content-Type':'application/json', Authorization:'Bearer '+this.token}, body: body?JSON.stringify(body):undefined});
      const j = await r.json().catch(()=>({})); if(!r.ok) throw new Error(j.error||('خطا '+r.status)); return j; }
    async listen(){ if(this.listening) return; this.listening=true;
      while(!this.stopped){
        try{ const r = await this.api('GET','/poll?after='+this.seq+'&wait=25'); this.seq=r.seq; for(const e of r.events) this._event(e); }
        catch(e){ await new Promise(r=>setTimeout(r,3000)); }
      } }
    stop(){ this.stopped=true; }
    _state(s, extra){ this.state=s; try{ this.onState(s, Object.assign({call:this.call}, extra||{})); }catch(e){} }
    _event(e){
      if(e.type==='incoming'){ if(this.call && this.call.id!==e.call){ return; } this.onIncoming({id:e.call, name:e.fromName, ext:e.fromExt}); return; }
      if(!this.call || e.call!==this.call.id){ this._stash=this._stash||{}; const st=this._stash[e.call]=this._stash[e.call]||{cands:[]};
        if(e.type==='offer') st.offer=e.data; else if(e.type==='candidate') st.cands.push(e.data); else if(e.type==='ended') st.ended=true; return; }
      if(e.type==='offer'){ this.offer=e.data; if(this.call.accepting) this._answer(); }
      else if(e.type==='accept'){ this._state('connecting'); }
      else if(e.type==='answer'){ this.pc && this.pc.setRemoteDescription(e.data).then(()=>this._flush()).catch(()=>{}); }
      else if(e.type==='candidate'){ if(this.pc && this.pc.remoteDescription) this.pc.addIceCandidate(e.data).catch(()=>{}); else this.pending.push(e.data); }
      else if(e.type==='ended'){ this._end(e.reason||'ended'); } }
    async _flush(){ for(const c of this.pending.splice(0)) { try{ await this.pc.addIceCandidate(c); }catch(e){} } }
    async _pc(){
      const ice = await this.api('GET','/ice');
      this.pc = new RTCPeerConnection({iceServers: ice.iceServers});
      this.stream = await navigator.mediaDevices.getUserMedia({audio:{echoCancellation:true, noiseSuppression:true, autoGainControl:true}, video:false});
      this.stream.getTracks().forEach(t=>this.pc.addTrack(t, this.stream));
      this.pc.onicecandidate = ev=>{ if(ev.candidate && this.call) this.api('POST','/calls/'+this.call.id+'/signal',{type:'candidate', data:ev.candidate.toJSON()}).catch(()=>{}); };
      this.pc.ontrack = ev=>{ if(!this.audio){ this.audio=new Audio(); this.audio.autoplay=true; } this.audio.srcObject = ev.streams[0]; this.audio.play().catch(()=>{}); };
      this.pc.onconnectionstatechange = ()=>{ const s=this.pc&&this.pc.connectionState;
        if(s==='connected'){ this.call.connectedAt=Date.now(); this._state('connected'); }
        else if(s==='failed'){ this._state('failed'); this.hangup(); } };
    }
    async dial(to){
      if(this.call) throw new Error('یک تماس در جریان است.');
      const r = await this.api('POST','/calls',{to:String(to)});
      if(r.status==='busy'){ this._state('busy',{name:r.toName}); return r; }
      this.call = {id:r.id, name:r.toName, ext:r.toExt, outgoing:true}; this._state('ringing');
      try{ await this._pc(); const offer = await this.pc.createOffer(); await this.pc.setLocalDescription(offer);
        await this.api('POST','/calls/'+r.id+'/signal',{type:'offer', data:{type:offer.type, sdp:offer.sdp}}); }
      catch(e){ this._state('error',{message: micError(e)}); this.hangup(); }
      return r; }
    async answer(id, name){
      this.call = {id, name, outgoing:false, accepting:true};
      const st=(this._stash||{})[id]; if(st){ if(st.ended){ this.call=null; this._state('ended',{reason:'missed'}); return; } if(st.offer) this.offer=st.offer; this.pending.push(...st.cands); }
      try{ await this._pc(); await this.api('POST','/calls/'+id+'/signal',{type:'accept'}); this._state('connecting');
        if(!this.offer){ const r = await this.api('GET','/poll?after=0&wait=0'); for(const e of r.events) if(e.call===id && e.type==='offer') this.offer=e.data;
          for(const e of r.events) if(e.call===id && e.type==='candidate') this.pending.push(e.data); }
        if(this.offer) await this._answer(); }
      catch(e){ this._state('error',{message: micError(e)}); this.hangup(); } }
    async _answer(){ if(!this.pc || !this.offer || this.answered) return; this.answered=true;
      await this.pc.setRemoteDescription(this.offer); await this._flush();
      const ans = await this.pc.createAnswer(); await this.pc.setLocalDescription(ans);
      await this.api('POST','/calls/'+this.call.id+'/signal',{type:'answer', data:{type:ans.type, sdp:ans.sdp}}); }
    reject(id){ return this.api('POST','/calls/'+id+'/signal',{type:'reject'}).catch(()=>{}); }
    hangup(){ if(this.call) this.api('POST','/calls/'+this.call.id+'/signal',{type:'hangup'}).catch(()=>{}); this._end('hangup'); }
    mute(on){ if(this.stream) this.stream.getAudioTracks().forEach(t=>t.enabled=!on); }
    _end(reason){ if(!this.call) return; const c=this.call;
      try{ this.pc && this.pc.close(); }catch(e){} try{ this.stream && this.stream.getTracks().forEach(t=>t.stop()); }catch(e){}
      this.pc=null; this.stream=null; this.pending=[]; this.offer=null; this.answered=false; this.call=null;
      this._state('ended',{reason, call:c, seconds: c.connectedAt? Math.round((Date.now()-c.connectedAt)/1000):0}); }
  }
  function micError(e){ const n = e && e.name || ''; if(/NotAllowed|Permission/i.test(n)) return 'اجازهٔ میکروفون داده نشد.'; if(/NotFound/i.test(n)) return 'میکروفونی پیدا نشد.'; return (e && e.message) || 'تماس برقرار نشد.'; }
  window.PhoneLine = PhoneLine;
})();
