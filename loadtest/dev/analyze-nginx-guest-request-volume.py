import collections,datetime,glob,gzip,json,re
from urllib.parse import urlsplit
now=datetime.datetime.now(datetime.timezone.utc).replace(second=0,microsecond=0)
start=now-datetime.timedelta(days=7)
rx=re.compile(r'\[([^\]]+)\]\s+"(GET|POST)\s+(\S+)\s+HTTP/[^\"]+"\s+(\d{3})')
patterns={'guest_auth':('POST',re.compile(r'^/api/fundings/share/[^/]+/contributions/guest/access$')),'public_funding_detail':('GET',re.compile(r'^/api/fundings/share/[^/]+$'))}
buckets={k:collections.Counter() for k in patterns}; seconds={k:collections.Counter() for k in patterns};status={k:collections.Counter() for k in patterns}
files=glob.glob('/var/log/nginx/access.log*'); scanned=0;parsed=0;recent=0
for path in files:
 try:
  open_fn=gzip.open if path.endswith('.gz') else open
  with open_fn(path,'rt',encoding='utf-8',errors='replace') as f:
   for line in f:
    scanned+=1;m=rx.search(line)
    if not m: continue
    try: t=datetime.datetime.strptime(m.group(1),'%d/%b/%Y:%H:%M:%S %z').astimezone(datetime.timezone.utc)
    except ValueError: continue
    parsed+=1
    if not start <= t < now: continue
    recent+=1;method=m.group(2)
    try: url=urlsplit(m.group(3)).path
    except ValueError: continue
    for key,(expected,pattern) in patterns.items():
     if method==expected and pattern.fullmatch(url):
      buckets[key][int(t.timestamp())//60]+=1;seconds[key][int(t.timestamp())]+=1;status[key][m.group(4)]+=1
 except OSError: continue
mins=int((now-start).total_seconds()//60)
result={'start_utc':start.isoformat(),'end_exclusive_utc':now.isoformat(),'files':len(files),'lines_scanned':scanned,'lines_parsed':parsed,'recent_requests_all_paths':recent,'window_minutes':mins,'categories':{}}
for key in patterns:
 c=buckets[key];series=sorted([0]*(mins-len(c))+list(c.values()))
 def q(p):return series[max(0,__import__('math').ceil(len(series)*p)-1)]
 result['categories'][key]={'total_requests':sum(c.values()),'nonzero_minutes':len(c),'mean_per_minute':round(sum(c.values())/mins,4),'p95_per_minute_including_zero':q(.95),'p99_per_minute_including_zero':q(.99),'max_per_minute':max(c.values(),default=0),'max_per_second':max(seconds[key].values(),default=0),'statuses':dict(sorted(status[key].items()))}
print(json.dumps(result,ensure_ascii=False))
