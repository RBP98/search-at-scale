// k6-search.js
import { Counter } from 'k6/metrics';
import grpc from 'k6/net/grpc';
import { check, sleep } from 'k6';

const ADDR = __ENV.K6_ADDR || 'localhost:8080';  // set to envoy:8080 when running in Docker
const HOT  = ['iphone','laptop','samsung tv','nikon','headphones','ipad','apple watch','monitor'];
const COLD = ['tripod clamp','usb-c hub 8-in-1','gaming chair black','dslr sling'];
export const grpc_errors = new Counter('grpc_errors');
export const options = {
  scenarios: {
    search: {
      executor: 'constant-arrival-rate',
      rate: 800,              // start at 800 rps; we’ll ramp later
      timeUnit: '1s',
      duration: '90s',
      preAllocatedVUs: 100,
      maxVUs: 200,
    },
  },

//scenarios: {
//    warm: { executor: 'constant-arrival-rate', rate: 100, timeUnit: '1s',
//            duration: '15s', preAllocatedVUs: 50, maxVUs: 100 },
//    main: { startTime: '15s', executor: 'constant-arrival-rate', rate: 800, timeUnit: '1s',
//            duration: '75s', preAllocatedVUs: 120, maxVUs: 200 },
//  },
  thresholds: { 'grpc_req_duration{method:Search}': ['p(95)<120'],
                'grpc_errors{code:Unavailable}': ['count==0'],
                'grpc_errors{code:Internal}':    ['count==0'],
                'grpc_errors{code:DeadlineExceeded}': ['count==0'],},

};

const client = new grpc.Client();
client.load(['../../search-api/src/main/proto'], 'search.proto');

// each VU has its own copy of module state, so this flag is per-VU
let connected = false;

export default () => {
  if (!connected) { client.connect(ADDR, { plaintext: true }); connected = true; }

  const hot = Math.random() < 0.8;
  const q = hot ? HOT[Math.floor(Math.random()*HOT.length)]
                : COLD[Math.floor(Math.random()*COLD.length)];

  const res = client.invoke('search.SearchService/Search', { q, page: 0, page_size: 20 });

  if (res.status !== grpc.StatusOK) {
      grpc_errors.add(1, { code: String(res.status) }); // code tag
    }

  check(res, { 'status OK': (r) => r && r.status === grpc.StatusOK });



  sleep(0.05); // tiny think-time to smooth arrivals
};

export function teardown() {
  if (connected) client.close();
}
