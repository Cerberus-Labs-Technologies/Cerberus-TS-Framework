// IPC-only fixture. Does not connect to TeamSpeak or publish any media.
import {createInterface} from 'node:readline';
let state={connected:true,clientId:400,channelId:1,phase:'STOPPED',paused:false,volume:25,queued:[],viewers:0};
const input=createInterface({input:process.stdin});
input.on('line',line=>{
 const b=JSON.parse(line);
 if(b.action==='close'){input.close();return;}
 if(b.action==='init')state={...state,channelId:b.config.channelId};
 if(b.action==='volume')state.volume=b.volume;
 if(b.action==='move')state={...state,channelId:b.channelId,current:null,queued:[],phase:'STOPPED'};
 if(b.action==='play')state={...state,current:b.source,title:'Lokaler Testfilm',phase:'PLAYING',paused:false};
 if(b.action==='pause')state={...state,paused:true,phase:'PAUSED'};
 if(b.action==='resume')state={...state,paused:false,phase:'PLAYING'};
 if(b.action==='stop')state={...state,current:null,phase:'STOPPED',paused:false,queued:[]};
 if(b.action==='enqueue')state.queued.push(b.source);
 console.log(JSON.stringify({requestId:b.requestId,status:state}));
});
input.on('close',()=>process.exit(0));
