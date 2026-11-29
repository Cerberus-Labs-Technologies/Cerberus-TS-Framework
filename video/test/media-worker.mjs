/** Local QA only: production publisher, encoder, preview and IPC; TS connection is a fixture. */
import {createInterface} from 'node:readline';
import {EventEmitter} from 'node:events';
import {spawnSync} from 'node:child_process';
import {mkdir,copyFile} from 'node:fs/promises';
import {join} from 'node:path';
import {VideoPublisher} from '../publisher.mjs';
if(process.env.CERBERUS_VIDEO_TEST_FIXTURE!=='1')process.exit(2);
const input=createInterface({input:process.stdin});let publisher,chain=Promise.resolve();
const send=data=>process.stdout.write(JSON.stringify(data)+'\n');
input.on('line',line=>{chain=chain.then(async()=>{
 const body=JSON.parse(line);
 try{
  if(body.action==='init'){
   const cfg=body.config;await mkdir(cfg.files,{recursive:true});
   const file=join(cfg.files,'clip.mp4');
   const result=spawnSync(cfg.ffmpeg,['-v','error','-y','-f','lavfi','-i','testsrc2=size=320x180:rate=25','-f','lavfi','-i','sine=frequency=440:sample_rate=48000','-t','300','-c:v','mpeg4','-c:a','aac',file]);
   if(result.status!==0)throw new Error('Video-Testdatei konnte nicht erstellt werden.');
   await copyFile(file,join(cfg.files,'next.mp4'));
   publisher=new VideoPublisher({...cfg,stun:'stun:127.0.0.1:9'},status=>send({event:'status',status}));
   publisher.client={view:{client:()=>({channelID:BigInt(cfg.channelId),type:0})},disconnect:async()=>{}};
   publisher.streams={publish:async()=>{const stream=new EventEmitter();stream.id='fixture-'+Date.now();stream.stop=async()=>{};return stream;},dispose(){}};
   publisher.state.connected=true;publisher.state.clientId=142;
  }else if(body.action==='close'){await publisher.close();input.close();return;}
  else if(body.action.startsWith('preview.')){const result=await publisher.preview(body);send({requestId:body.requestId,result,status:publisher.snapshot()});return;}
  else await publisher.action(body);
  send({requestId:body.requestId,status:publisher.snapshot()});
 }catch(error){send({requestId:body.requestId,error:error.message.startsWith('Video')?error.message:'Video-Fixture fehlgeschlagen.'});}
}).catch(()=>input.close());});
input.on('close',()=>{void chain.finally(async()=>{await publisher?.close();process.exit(0);});});
