import {test} from 'node:test';
import assert from 'node:assert/strict';
import {RTCPeerConnection} from 'werift';
import {PreviewSessions} from '../preview.mjs';
import {peerConfig,addMediaTracks} from '../publisher.mjs';
const owner='a'.repeat(64),other='b'.repeat(64);
const factory=()=>{const pc=new RTCPeerConnection({...peerConfig({}),iceServers:[]});return {pc,...addMediaTracks(pc)};};
test('web previews bind sessions to their token, enforce capacity and validate signalling',async()=>{
 const previews=new PreviewSessions(factory,s=>s,()=>{},{limit:1});
 try {
  const result=await previews.open(owner);assert.match(result.offer,/VP8\/90000/);assert.match(result.session,/^[a-f0-9-]{36}$/);
  assert.throws(()=>previews.poll(other,result.session),/beendet/);
  await assert.rejects(previews.answer(other,result.session,'v=0'),/beendet/);
  await assert.rejects(previews.disconnect(other,result.session),/beendet/);
  await assert.rejects(previews.open(owner),/ausgelastet/);
  await assert.rejects(previews.candidates(owner,result.session,[{candidate:'candidate:bad\nsecret'}]),/ungültige/);
  await assert.rejects(previews.candidates(owner,result.session,[{candidate:'candidate:bad\x01'}]),/ungültige/);
  assert.throws(()=>previews.poll(owner,result.session,65),/ungültiger/);
  assert.ok(Array.isArray(previews.poll(owner,result.session).candidates));
  await previews.disconnect(owner,result.session);assert.equal(previews.sessions.size,0);
 }finally{await previews.close();}
});
test('abandoned previews expire and stopping the source closes all peer connections',async()=>{
 const previews=new PreviewSessions(factory,s=>s,()=>{},{idleMs:20});
 const result=await previews.open(owner);const entry=previews.sessions.get(result.session);
 previews.expire(Date.now()+21);assert.equal(previews.sessions.size,0);
 await entry.pc.close();
 const another=await previews.open(owner);const next=previews.sessions.get(another.session);
 await previews.close();assert.equal(previews.sessions.size,0);assert.equal(next.pc.connectionState,'closed');
 await assert.rejects(previews.open(owner),/beendet/);
});

test('slow candidate resolution cannot block playback control IPC',async()=>{
 const previews=new PreviewSessions(()=>{const peer=factory();peer.pc.addIceCandidate=()=>new Promise(()=>{});return peer;},s=>s,()=>{});
 try{
  const session=await previews.open(owner);
  const result=await Promise.race([previews.candidates(owner,session.session,[{candidate:'candidate:1 1 udp 123 test.local 20000 typ host',sdpMid:'0',sdpMLineIndex:0}]),new Promise((_,reject)=>setTimeout(()=>reject(new Error('candidate lookup blocked IPC')),100))]);
  assert.equal(result.accepted,true);
 }finally{await previews.close();}
});
