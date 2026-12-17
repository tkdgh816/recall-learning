import fs from 'node:fs'
import {execFileSync} from 'node:child_process'
import http from 'node:http'
import assert from 'node:assert/strict'
import {gunzipSync} from 'node:zlib'
import {fileURLToPath} from 'node:url'
const dir=fs.realpathSync('build/experiment')
const script=fileURLToPath(new URL('./replay.js',import.meta.url))
const d=(...args)=>execFileSync('docker',args,{encoding:'utf8',maxBuffer:30*1024*1024}).trim()
const network='recall-08-'+process.pid
const containers={}
const modes={off:0,l1:1,l5:5,l9:9,min:5}
function cpu(id) {
  return Number(d('exec',id,'cat','/sys/fs/cgroup/cpu.stat').match(/usage_usec (\d+)/)[1])
}
const cpus=['round,mode,cpuUsec,requests']
const timings=['round,stage,index,file,mode,status,ms,gzip']
const sizes=['file,mode,raw,bytes,gzip']
function sample(id,file,mode){
  const port=Number(d('port',id,'80/tcp').split(':').at(-1))
  return new Promise((resolve,reject)=>{
    const req=http.get({host:'127.0.0.1',port,path:'/'+file,headers:{'Accept-Encoding':'gzip'}},res=>{
      const parts=[]
      res.on('data',b=>parts.push(b))
      res.on('end',()=>{
        try {
          const gz=res.headers['content-encoding']==='gzip'
          const body=Buffer.concat(parts)
          const raw=fs.readFileSync(dir+'/json/'+file)
          assert.equal(res.statusCode,200)
          assert.ok(raw.equals(gz?gunzipSync(body):body))
          assert.equal(gz,mode!=='off' && (mode!=='min'||raw.length>=4096))
          sizes.push([file,mode,raw.length,body.length,+gz].join(','))
          resolve()
        } catch(e) { reject(e) }
      })
    })
    req.on('error',reject)
  })
}
d('network','create',network)
try {
  for(const [mode,level] of Object.entries(modes)){
    const conf=dir+'/'+mode+'.conf'
    fs.writeFileSync(conf,`server {
      listen 80;
      access_log off;
      root /usr/share/nginx/html;
      gzip ${level?'on':'off'};
      gzip_comp_level ${level||1};
      gzip_min_length ${mode==='min'?4096:1};
      gzip_types application/json;
      gzip_vary on;
    }`)
    containers[mode]=d('run','-d','--rm','--network',network,'--network-alias',mode,
      '-p','127.0.0.1::80','-e','NGINX_ENTRYPOINT_WORKER_PROCESSES_AUTOTUNE=','-v',conf+':/etc/nginx/conf.d/default.conf:ro',
      '-v',dir+'/json:/usr/share/nginx/html:ro','nginx:1.27')
  }
  for(const [mode,id] of Object.entries(containers)){
    for (const file of fs.readdirSync(dir+'/json').filter(x=>x.endsWith('.json'))) await sample(id,file,mode)
  }
  fs.writeFileSync(dir+'/sizes.csv',sizes.join('\n')+'\n')
  for(let run=0; run<=5; run++){
    const start=Object.values(containers).map(cpu)
    const csv=dir+'/k6.log'
    const fd=fs.openSync(csv,'w')
    try {
      execFileSync('docker',['run','--rm','--network',network,'-v',script+':/src.js:ro',
        'grafana/k6:1.0.0','run','--quiet','--no-usage-report','--log-format','raw','-e','SECONDS_PER_STAGE='+(run?20:10),'/src.js'],
        {stdio:['ignore','ignore',fd]})
    } finally {fs.closeSync(fd)}
    const end=Object.values(containers).map(cpu)
    const lines=fs.readFileSync(csv,'utf8').split(/\r?\n/).filter(x=>/^v\d+,/.test(x))
    console.log('round',run,'samples',lines.length)
    assert.ok(lines.length>0)
    if(!run) continue
    for (const line of lines) timings.push(run+','+line)
    Object.keys(containers).forEach((k,i)=>cpus.push([run,k,end[i]-start[i],lines.filter(l=>l.split(',')[3]===k).length].join(',')))
    fs.writeFileSync(dir+'/cpu.csv',cpus.join('\n')+'\n')
    fs.writeFileSync(dir+'/timings.csv',timings.join('\n')+'\n')
  }
} finally {
  for(const id of Object.values(containers)) d('stop','-t','1',id)
  d('network','rm',network)
}
