import {execFileSync} from 'node:child_process'
import fs from 'node:fs'
import http from 'node:http'
import {gunzipSync} from 'node:zlib'
import assert from 'node:assert/strict'
const dir = fs.realpathSync('build/experiment')
const input = fs.readFileSync(0,'utf8').trim().split('\n')
const docker = (...args) => execFileSync('docker',args,{encoding:'utf8'}).trim()
const modes = {off:0,l1:1,l5:5,l9:9,min:5}
const locations = Object.entries(modes).map(([k,v]) => `
location /${k}/api/ {
    proxy_pass http://host.docker.internal:8082/api/;
    proxy_set_header Accept-Encoding "";
    gzip ${v?'on':'off'};
    gzip_comp_level ${v||1};
    gzip_min_length ${k==='min'?4096:1};
    gzip_types application/json;
    gzip_vary on;
}`).join('\n')
fs.writeFileSync(dir+'/api.conf','server { listen 80; access_log off; '+locations+' }')
const get = (port,path,token) => new Promise((resolve,reject)=>{
  const req = http.get({host:'127.0.0.1',port,path,headers:{Authorization:'Bearer '+token,'Accept-Encoding':'gzip'}},res=>{
    const parts=[]
    res.on('data',part=>parts.push(part))
    res.on('end',()=>resolve([res,Buffer.concat(parts)]))
  })
  req.setTimeout(10000,()=>req.destroy(new Error('timeout')))
  req.on('error',reject)
})
const id = docker('run','-d','--rm','--label','recall.exp=08','-p','127.0.0.1:8182:80','-v',dir+'/api.conf:/etc/nginx/conf.d/default.conf:ro','nginx:1.27')
const csv=['members,api,mode,round,ms,raw,bytes,gzip,vary,lengthHeader']
try {
  await new Promise(r=>setTimeout(r,1000))
  for(const line of input) {
    const [m,meeting,q,set,token]=line.split(' ')
    const paths = {stats:'meetings/'+meeting+'/question-stats',candidates:'meetings/'+meeting+'/candidates',answers:'learning/questions/'+q+'/first-answers',set:'problem-sets/'+set}
    for(const [kind,path] of Object.entries(paths)) {
      const keys=['direct',...Object.keys(modes)]
      for(let r=-1;r<5;r++) for(let i=0;i<keys.length;i++) {
        const mode=keys[(i+r+1)%keys.length]
        const direct=mode==='direct'
        const start=performance.now()
        const [res,body]=await get(direct?8082:8182,(direct?'':'/'+mode)+'/api/'+path,token)
        const ms=(performance.now()-start).toFixed(3)
        assert.equal(res.statusCode,200,kind+' '+mode+' '+res.statusCode)
        const gz=res.headers['content-encoding']==='gzip'
        const vary=String(res.headers.vary).toLowerCase().includes('accept-encoding')
        if (gz) assert.ok(vary)
        else if (!['direct','off','min'].includes(mode)) throw Error('gzip missing')
        const raw=gz?gunzipSync(body):body
        JSON.parse(raw)
        if(r===-1 && direct) fs.writeFileSync(dir+'/json/'+kind+m+'.json',raw)
        if(r>=0) csv.push([m,kind,mode,r,ms,raw.length,body.length,+gz,+vary,+!!res.headers['content-length']].join(','))
      }
    }
  }
  fs.writeFileSync(dir+'/api.csv',csv.join('\n')+'\n')
} finally {docker('stop','-t','1',id)}
