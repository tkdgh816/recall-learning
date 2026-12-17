import http from 'k6/http'
import exec from 'k6/execution'
const modes=['off','l1','l5','l9','min']
const names=['stats','candidates','answers','set']
const seconds=Number(__ENV.SECONDS_PER_STAGE)
const scenarios={}
for (let i=0;i<3;i++) {
  const vus=[1,10,30][i]
  scenarios['v'+vus]={executor:'constant-arrival-rate',rate:8,timeUnit:'1s',
    duration:seconds+'s',preAllocatedVUs:vus,maxVUs:vus,startTime:(i*seconds)+'s',gracefulStop:'2s'}
}
export const options={scenarios,thresholds:{http_req_failed:['rate==0']}}
export default function() {
  const n=exec.scenario.iterationInTest
  const file=names[n%4]+[5,20,50,100][Math.floor(n/4)%4]+'.json'
  for(let j=0;j<5;j++){
    const mode=modes[(j+n)%5]
    const r=http.get('http://'+mode+'/'+file,{headers:{'Accept-Encoding':'gzip'},timeout:'2s'})
    console.log([exec.scenario.name,n,file,mode,r.status,r.timings.duration,r.headers['Content-Encoding']==='gzip'?1:0].join(','))
  }
}
