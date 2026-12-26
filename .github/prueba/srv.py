import http.server,socketserver,os,time,sys
state={'down':0.0}
def items(a,b):
    for i in range(a,b):
        k=i%10
        if k<6: yield f'#EXTINF:-1 group-title="{["Accion","Comedia","Terror","Drama","Infantil","Anime"][i%6]}" tvg-logo="http://10.0.2.2:8000/p.jpg",Pelicula {i} ({1980+i%46})\nhttp://10.0.2.2:8000/movie/{i}/v.mp4\n'
        elif k<8: yield f'#EXTINF:-1 group-title="Noticias {i%5}" tvg-logo="",Canal {i}\nhttp://10.0.2.2:8000/live/{i}\n'
        else:
            for r in range(2): yield f'#EXTINF:-1 group-title="Series Drama" tvg-logo="",Serie {i//40} S01E0{i%4+1}\nhttp://10.0.2.2:8000/series/{i//40}/{i%4}/v.mp4\n'
class H(http.server.BaseHTTPRequestHandler):
    protocol_version='HTTP/1.1'
    def log_message(s,*a): pass
    def do_GET(s):
        p=s.path
        if p=='/corta': state['corta']=1; s.send_response(200); s.send_header('Content-Length','0'); s.end_headers(); return
        if p=='/corte': state['down']=time.time()+35; s.send_response(200); s.send_header('Content-Length','0'); s.end_headers(); return
        if time.time()<state['down']: s.connection.close(); return
        if p.startswith('/l'):
            s.send_response(200); s.send_header('Connection','close'); s.end_headers()
            s.wfile.write(b'#EXTM3U\n')
            if p=='/l1.m3u':
                for x in items(0,1500 if state.get('corta') else 20000): s.wfile.write(x.encode())
            elif p=='/l2.m3u':
                for n,x in enumerate(items(20000,32000)):
                    s.wfile.write(x.encode())
                    if n%100==0: s.wfile.flush(); time.sleep(.8)
            s.close_connection=True; return
        f='v.mp4' if p.endswith('.mp4') else 'p.jpg'
        d=open(f,'rb').read(); a=0
        r=s.headers.get('Range')
        if r: a=int(r.split('=')[1].split('-')[0])
        s.send_response(206 if r else 200); s.send_header('Content-Length',str(len(d)-a)); s.send_header('Accept-Ranges','bytes')
        if r: s.send_header('Content-Range',f'bytes {a}-{len(d)-1}/{len(d)}')
        s.send_header('Content-Type','video/mp4' if f=='v.mp4' else 'image/jpeg'); s.end_headers()
        try:
            for o in range(a,len(d),65536):
                if f=='v.mp4':
                    if time.time()<state['down']: s.connection.close(); return
                    if o-a>600000: time.sleep(65536/(RATE*1.3))
                s.wfile.write(d[o:o+65536])
        except Exception: pass
RATE=os.path.getsize('v.mp4')/240
class S(socketserver.ThreadingMixIn,http.server.HTTPServer): daemon_threads=True
S(('0.0.0.0',8000),H).serve_forever()
