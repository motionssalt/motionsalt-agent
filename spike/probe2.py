import subprocess, json, time, os, threading, queue, sys
def run_acp(msgs, wait=20):
    p = subprocess.Popen(["agy","acp"], stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, bufsize=1)
    q = queue.Queue()
    threading.Thread(target=lambda: [q.put(l) for l in p.stdout], daemon=True).start()
    errs=[]
    threading.Thread(target=lambda: [errs.append(l) for l in p.stderr], daemon=True).start()
    out=[]
    for m in msgs:
        p.stdin.write(json.dumps(m)+"\n"); p.stdin.flush()
        t=time.time()
        while time.time()-t < wait:
            try: l=q.get(timeout=1)
            except queue.Empty: continue
            out.append(l.strip())
            try:
                d=json.loads(l)
                if d.get("id")==m.get("id"): break
            except Exception: pass
    p.terminate()
    return out, "".join(errs)[-1500:]
init={"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":1,"clientCapabilities":{}}}
new={"jsonrpc":"2.0","id":2,"method":"session/new","params":{"cwd":"/tmp","mcpServers":[]}}
lst={"jsonrpc":"2.0","id":3,"method":"session/list","params":{}}
auth={"jsonrpc":"2.0","id":4,"method":"authenticate","params":{"methodId":"oauth-personal"}}
print("=== ACP unauth: init, session/new, session/list")
o,e=run_acp([init,new,lst]); 
for l in o[1:]: print(l[:1500])
print("stderr:",e)
print("=== ACP authenticate oauth-personal (does it emit URL?)")
o,e=run_acp([init,auth], wait=15)
for l in o[1:]: print(l[:1500])
print("stderr:",e)
print("=== login --no-browser with pipes")
p=subprocess.Popen(["agy","login","--no-browser"],stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,bufsize=1)
q=queue.Queue(); threading.Thread(target=lambda:[q.put(l) for l in p.stdout],daemon=True).start()
t=time.time(); lines=[]
while time.time()-t<10:
    try: lines.append(q.get(timeout=1))
    except queue.Empty: pass
print("".join(lines)[:1800])
p.stdin.write("4/0INVALIDCODE\n"); p.stdin.flush()
t=time.time(); lines=[]
while time.time()-t<15 and p.poll() is None:
    try: lines.append(q.get(timeout=1))
    except queue.Empty: pass
print("after bad code:", "".join(lines)[:1500], "rc=",p.poll())
if p.poll() is None: p.terminate()
print("login --status rc:", subprocess.run(["agy","login","--status"],capture_output=True,text=True).returncode)
