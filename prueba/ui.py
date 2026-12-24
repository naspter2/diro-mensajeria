import subprocess, re, time, base64, io, json, threading, glob, sys
from PIL import Image
PKG='co.diro.mensajeria'; fails=[]
def sh(c, t=60): return subprocess.run(c, shell=True, capture_output=True, text=True, timeout=t).stdout
def adb(c): return sh('adb shell '+json.dumps(c))
def dump():
    for _ in range(6):
        adb('uiautomator dump /sdcard/u.xml'); x=sh('adb exec-out cat /sdcard/u.xml')
        w=re.search(r'text="Wait"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',x)
        if w and 'responding' in x: a=list(map(int,w.groups())); adb('input tap %d %d'%((a[0]+a[2])//2,(a[1]+a[3])//2)); time.sleep(1); continue # el inicio del emulador se trabo, no la app
        if '<node' in x: return x
        time.sleep(1)
    return ''
def nodes(x):
    out=[]
    for m in re.finditer(r'<node [^>]*>', x):
        n=dict(re.findall(r'([\w-]+)="([^"]*)"', m[0])); b=list(map(int,re.findall(r'\d+', n.get('bounds','')))); n['b']=b
        out.append(n)
    return out
def find(f, tmo=12):
    t=time.time()
    while time.time()-t<tmo:
        for n in nodes(dump()):
            if f(n): return n
        time.sleep(.4)
def center(n): b=n['b']; return (b[0]+b[2])//2,(b[1]+b[3])//2
def tapn(n): adb('input tap %d %d'%center(n)); time.sleep(.6)
def tap(text, tmo=12):
    n=find(lambda n:n.get('text','').lower()==text.lower() and n.get('enabled')=='true', tmo)
    if not n: fails.append('no encuentro '+text); print('FALLA no encuentro',text,[k['text'] for k in nodes(dump()) if k.get('text')]); shot('falla_'+text.replace(' ','_')); return
    tapn(n)
def tapd(desc):
    n=find(lambda n:n.get('content-desc','')==desc)
    if n: tapn(n)
    else: fails.append('no encuentro '+desc); print('FALLA no encuentro',desc)
def rid(i): return lambda n:n.get('resource-id','')==PKG+':id/'+i
def scroll_to(i):
    for _ in range(6):
        n=next((n for n in nodes(dump()) if rid(i)(n)),None)
        if n and n['b'][3]-n['b'][1]>60: return n
        adb('input swipe 540 1500 540 1000 300'); time.sleep(.5)
def keys(text):
    for c in text: adb("input text '"+('%s' if c==' ' else c)+"'")
    time.sleep(.4)
def typ(i, text):
    for _ in range(5): # al abrirse el teclado los campos se corren: se comprueba antes de escribir
        n=scroll_to(i)
        if n:
            if n.get('focused')!='true': hide(); n=scroll_to(i) or n; tapn(n); time.sleep(.8)
            n=next((n for n in nodes(dump()) if rid(i)(n)),None)
            if n and n.get('focused')=='true': break
        hide()
    else: fails.append('campo '+i); print('FALLA campo',i); shot('falla_campo_'+i); return
    keys(text)
def fill(text):
    # campo de una ventana: el teclado la mueve, asi que se comprueba lo que quedo escrito
    for k in range(4):
        e=[x for x in nodes(dump()) if x.get('class')=='android.widget.EditText'][-1]
        if e.get('focused')!='true': tapn(e); time.sleep(1)
        adb('input keyevent 123'); [adb('input keyevent 67') for _ in range(14)]; time.sleep(.5); keys(text)
        got=[x for x in nodes(dump()) if x.get('class')=='android.widget.EditText'][-1].get('text')
        print('   escrito:',got)
        if got==text: return
    fails.append('ventana '+text)
def hide(): 
    if 'mInputShown=true' in adb('dumpsys input_method'): adb('input keyevent 4'); time.sleep(.8)
def sees(what, text, tmo=15):
    n=find(lambda n: text.lower() in n.get('text','').replace('&#10;',' ').lower(), tmo); print(('ok     ' if n else 'FALLA  ')+what)
    if not n: fails.append(what); print('   en pantalla:',[k['text'] for k in nodes(dump()) if k.get('text')])
    return n
def shot(name):
    p=subprocess.run('adb exec-out screencap -p',shell=True,capture_output=True).stdout
    try: im=Image.open(io.BytesIO(p)).convert('RGB')
    except Exception as e: print('sin captura',e); return
    im=im.resize((400,int(im.height*400/im.width))); b=io.BytesIO(); im.save(b,'JPEG',quality=62)
    s=base64.b64encode(b.getvalue()).decode(); print('IMG_BEGIN '+name)
    for i in range(0,len(s),1000): print('IMG '+s[i:i+1000])
    print('IMG_END',flush=True)
def crash(where):
    c=sh('adb logcat -d -b crash')
    if PKG in c: fails.append('se cerro en '+where); print('FALLA CIERRE en',where,c[-3500:])
class Host:
    def __init__(s,*a):
        s.log=[]; s.p=subprocess.Popen(['java','-cp','host:host/json.jar','co.diro.mensajeria.Host',*a],stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True)
        threading.Thread(target=lambda:[s.log.append(l.strip()) for l in s.p.stdout],daemon=True).start()
    def send(s,**k): s.p.stdin.write(json.dumps(k)+'\n'); s.p.stdin.flush()
    def until(s,what,t,tmo=25):
        e=time.time()+tmo
        while time.time()<e:
            if any(t in l for l in s.log[-3:]): print('ok     '+what); return
            time.sleep(.2)
        fails.append(what); print('FALLA ',what,s.log[-3:])
apk=glob.glob('app/build/outputs/apk/debug/*.apk')[0]; print(sh('adb install -r -g '+apk,180))
adb('dumpsys deviceidle whitelist +'+PKG); adb('settings put secure show_ime_with_hard_keyboard 0'); adb('settings put global hide_error_dialogs 1'); sh('adb logcat -c')
start=lambda: (adb('am start -W -n '+PKG+'/.MainActivity'), time.sleep(2))
PARTE=sys.argv[1]
def admin():
  global code
  start(); sees('abre en la entrada','Código del equipo'); shot('01_entrada'); tapd('Cambiar a modo oscuro'); time.sleep(2); shot('01b_luna'); tapd('Cambiar a modo claro'); time.sleep(2); shot('01c_sol')
  tap('Soy el administrador'); sees('ofrece crear equipo','Crear equipo'); typ('name','Jefe'); typ('password','jefe123'); hide(); shot('02_crear_equipo'); tap('Crear equipo')
  sees('entra como administrador','Jefe · Administrador',30); sees('sin domicilios','No hay domicilios'); crash('entrar'); shot('03_admin_vacio')
  tap('Equipo'); n=sees('muestra el codigo','Código del equipo:'); code=re.search(r'([A-Z0-9]{4}-){2}[A-Z0-9]{4}',n['text'])[0].replace('-','') if n else ''
  tap('Nuevo mensajero'); e=[x for x in nodes(dump()) if x.get('class')=='android.widget.EditText']; tapn(e[0]); keys('Luis'); tapn([x for x in nodes(dump()) if x.get('class')=='android.widget.EditText'][1]); keys('luis123'); hide(); shot('04_nuevo_mensajero'); tap('Crear')
  sees('da los datos para entrar','luis123'); shot('05_datos'); tap('Cerrar'); sees('mensajero en la lista','Desconectado'); tap('Ver clave'); sees('el administrador ve la clave','luis123'); shot('05b_clave'); tap('Cambiar clave'); time.sleep(1)
  e=[x for x in nodes(dump()) if x.get('class')=='android.widget.EditText']; tapn(e[-1]); keys('luis999'); hide(); tap('Guardar'); sees('muestra la clave nueva','luis999'); tap('Cerrar')
  sh('adb forward tcp:47475 tcp:47475'); luis=Host('courier',code,'Luis','luis999'); luis.until('mensajero entra','STATE' if False else 'MSG',30)
  luis.send(t='place',lat=10.3997,lon=-75.5144); sees('conectado con ubicacion','ubicación de'); shot('06_equipo')
  tap('Domicilios'); tap('Nuevo domicilio'); time.sleep(1); shot('07_formulario'); tapn(find(rid('address'))); time.sleep(1.5); shot('07b_teclado'); typ('bill',''); time.sleep(1); shot('07c_teclado_abajo'); hide(); [adb('input swipe 540 900 540 1700 300') for _ in range(3)]; tap('Guardar'); 
  for i,t in (('client','Marta Perez'),('phone','3001234567'),('address','Calle 30 # 17-109, Manga, Cartagena'.replace('#','No')),('content','2 pizzas y 1 gaseosa'),('value','40000'),('fee','5000'),('bill','20000')): typ(i,t)
  hide(); scroll_to('courier'); sees('avisa que el billete no alcanza','no alcanza'); shot('08_billete'); tap('Guardar'); sees('no cierra con error','Nuevo domicilio')
  typ('bill',''); adb('input keyevent 123'); [adb('input keyevent 67') for _ in range(5)]; time.sleep(.5); keys('50000'); hide(); sees('calcula el cambio','5.000')
  n=scroll_to('courier'); tapn(n); tap('Luis'); shot('09_formulario_lleno'); tap('Guardar'); sees('queda esperando','Esperando respuesta de Luis'); shot('10_enviado'); crash('crear domicilio')
  luis.send(t='answer',id=1,accept=False,reason='Muy lejos'); sees('rechazado por asignar','Rechazado – por asignar'); shot('11_rechazado')
  tap('Asignar'); tap('Luis'); sees('reasignado','Esperando respuesta'); luis.send(t='answer',id=1,accept=True); sees('asignado','Asignado a Luis')
  tap('Mapa'); time.sleep(9); shot('12_mapa'); crash('mapa'); tap('Radio'); sees('radio del administrador','Canal libre'); shot('13_radio')
  n=find(rid('talk')); x,y=center(n) if n else (0,0); p=subprocess.Popen(['adb','shell','input swipe %d %d %d %d 3000'%(x,y,x,y)]); time.sleep(1.2); shot('14_hablando'); p.wait(); sees('suelta y queda libre','Canal libre'); crash('hablar')
  for s in ('recogido','en_camino','entregado'): luis.send(t='advance',id=1,to=s); time.sleep(.5)
  tap('Historial'); sees('historial','Entregado por Luis'); sees('encabezado del dia','1 entrega ·'); shot('15_historial')
  tap('Mensajero: todos'); time.sleep(1); shot('15b_quien'); tap('Luis'); sees('filtra por mensajero','Entregado por Luis'); tap('Fecha: todas'); time.sleep(1); shot('15c_calendario'); n=find(lambda n:n.get('text','').upper() in('OK','ACEPTAR')); tapn(n); time.sleep(1); sees('filtra por hoy','Entregado por Luis'); shot('15d_filtrado'); tap('Equipo'); sees('cuenta del mensajero','$5.000'); 
  adb('am force-stop '+PKG); start(); sees('sigue con la sesion abierta','Jefe · Administrador',20); tap('Historial'); sees('datos guardados','Entregado por Luis'); luis.p.kill()
  tap('Salir'); sees('pide confirmar','No se borra nada'); n=[x for x in nodes(dump()) if x.get('text','').lower()=='salir']; tapn(n[-1]); sees('vuelve a la entrada como administrador','Ingresar al Sistema'); shot('29_entrada_admin'); crash('salir')
  tap('Olvidé la contraseña'); time.sleep(1); shot('30_sin_bloqueo'); sees('sin PIN no deja, y no borra nada','Olvidé la contraseña')
  print(adb('locksettings set-pin 1234')); tap('Olvidé la contraseña'); time.sleep(3); shot('31_pin'); adb('input text 1234'); adb('input keyevent 66'); time.sleep(3); sees('dice el usuario','Usuario: Jefe'); shot('32_nueva')
  fill('nueva99'); hide(); tap('Guardar'); time.sleep(1); print('   avisos:',[l[-160:] for l in sh('adb logcat -d -s Toast NotificationService | tail -3').splitlines()]); typ('password','jefe123'); hide(); tap('Ingresar al Sistema'); time.sleep(3); sees('la vieja ya no sirve','Usuario o contraseña incorrectos')
  typ('password',''); adb('input keyevent 123'); [adb('input keyevent 67') for _ in range(8)]; time.sleep(.5); keys('nueva99'); hide(); shot('32b_antes'); tap('Ingresar al Sistema'); time.sleep(.3); shot('32c_despues'); sees('entra con la nueva','Jefe · Administrador',30); tap('Historial'); sees('todo sigue ahi','Entregado por Luis'); tap('Equipo'); sees('mismo codigo',code[:4]+'-'); shot('33_equipo'); crash('recuperar')
  tap('Cambiar contraseña'); time.sleep(3); adb('input text 1234'); adb('input keyevent 66'); time.sleep(3); fill('otra777'); hide(); tap('Guardar'); tap('Salir'); n=[x for x in nodes(dump()) if x.get('text','').lower()=='salir']; tapn(n[-1]); time.sleep(1); typ('password','otra777'); hide(); tap('Ingresar al Sistema'); sees('cambiada desde adentro','Jefe · Administrador',30); crash('cambiar')
  tap('Domicilios'); tap('Nuevo domicilio'); time.sleep(1)
  for i,t in (('client','Rosa'),('address','Calle 5'),('content','Libros'),('value','10000'),('fee','2000')): typ(i,t)
  hide(); n=scroll_to('courier'); tapn(n); tap('Luis'); tap('Guardar'); sees('segundo domicilio','Esperando respuesta de Luis')
  tap('Salir'); n=[x for x in nodes(dump()) if x.get('text','').lower()=='salir']; tapn(n[-1]); time.sleep(1); tap('Soy mensajero'); typ('name',''); adb('input keyevent 123'); [adb('input keyevent 67') for _ in range(9)]; time.sleep(.5); keys('Luis'); typ('password','luis999'); hide(); shot('40_mismo_celular'); tap('Ingresar al Sistema'); tap('Acepto')
  sees('mismo celular: entra como mensajero','Luis · Mensajero',30); sees('ve su domicilio','Domicilio nuevo'); shot('41_como_mensajero'); tap('Aceptar'); sees('lo acepta','Ya lo recogí'); crash('mismo celular')
  tap('Salir'); n=[x for x in nodes(dump()) if x.get('text','').lower()=='salir']; tapn(n[-1]); time.sleep(1); tap('Soy el administrador'); typ('name',''); adb('input keyevent 123'); [adb('input keyevent 67') for _ in range(9)]; time.sleep(.5); keys('Jefe'); typ('password','otra777'); hide(); tap('Ingresar al Sistema'); sees('vuelve como administrador','Jefe · Administrador',30); sees('ve que lo acepto','Asignado a Luis'); shot('42_de_vuelta'); crash('volver')
def mensajero():
  adb('am force-stop '+PKG); adb('cmd uimode night yes'); sh('adb forward --remove-all'); adb('svc wifi disable'); adb('svc data enable'); [time.sleep(2) for _ in range(30) if 'eth0' not in adb('ip -4 addr')]; print('redir',sh('adb emu redir add udp:47476:47474'),adb('ip -4 addr')); threading.Thread(target=lambda:[(sh('adb emu geo fix -75.5144 10.399%d'%(k%9)),time.sleep(3)) for k in range(60)],daemon=True).start()
  CODE='ABCDEFGHJKMN'; jefe=Host('admin',CODE,'Luis','luis123')
  start(); typ('name','luis'); typ('password','malamala'); typ('code',CODE); hide(); shot('16_entrada_oscura'); tap('Ingresar al Sistema'); sees('pide permiso para la ubicacion','verá tu ubicación en el mapa'); shot('16b_permiso'); tap('Acepto'); sees('avisa clave mala en la entrada','Usuario o contraseña incorrectos',30); sees('y no entro','Ingresar al Sistema'); shot('17_clave_mala')
  typ('name',''); adb('input keyevent 123'); [adb('input keyevent 67') for _ in range(6)]; time.sleep(.5); keys('Fantasma'); typ('password','loquesea'); hide(); tap('Ingresar al Sistema'); tap('Acepto'); sees('usuario que no existe: mismo mensaje','Usuario o contraseña incorrectos',30)
  typ('name',''); adb('input keyevent 123'); [adb('input keyevent 67') for _ in range(9)]; time.sleep(.5); keys('luis')
  typ('password','luis123'); hide(); tap('Ingresar al Sistema'); sees('sin domicilios','No tienes domicilios',30); jefe.until('el administrador lo ve con ubicacion','"place"',60)
  o=dict(client='Marta Perez',phone='3001234567',address='Calle 30 # 17-109, Manga, Cartagena',content='2 pizzas y 1 gaseosa',value=40000,fee=5000,payment='efectivo',bill=50000,courier='Luis')
  jefe.send(t='save',order=o); jefe.send(t='save',order=dict(o,client='Pedro',payment='transferencia',address='Av. Pedro de Heredia 45-20'))
  sees('llega el domicilio','Domicilio nuevo'); shot('18_nuevos'); print('barra:',[x for x in re.findall(r'android.title=\S+ \(([^)]*)\)',adb('dumpsys notification --noredact')) if 'onectado' in x]); print('avisos:',re.findall(r'android.title=\S+ \(([^)]*)\)',adb('dumpsys notification --noredact'))[:4])
  tap('No aceptar'); time.sleep(1); e=[x for x in nodes(dump()) if x.get('class')=='android.widget.EditText']; tapn(e[0]); keys('Muy lejos'); hide(); shot('19_motivo'); n=[x for x in nodes(dump()) if x.get('text','').lower()=='no aceptar']; tapn(n[-1]); jefe.until('el rechazo llega con motivo','Muy lejos')
  tap('Aceptar'); jefe.until('la aceptacion llega','asignado'); sees('sigue el paso','Ya lo recogí'); shot('20_aceptado'); tap('Ya lo recogí'); tap('Voy en camino'); tap('Entregado'); sees('confirma','no se puede deshacer'); n=[x for x in nodes(dump()) if x.get('text','').lower()=='entregado']; tapn(n[-1]); jefe.until('entrega registrada','entregado')
  sees('su cuenta','Hoy: 1 entregas'); tap('Historial'); sees('historial del mensajero','Entregado por Luis'); shot('21_historial_mensajero'); tap('Radio'); shot('22_radio_oscura'); crash('mensajero')
  jefe.p.kill(); tap('Domicilios'); sees('avisa que se fue el administrador','No se ve al administrador',45); shot('23_sin_admin'); crash('final')
(admin if PARTE=='admin' else mensajero)()
print('servicio:',re.findall(r'types=\S+|foregroundServiceType=\S+',adb('dumpsys activity services '+PKG))[:2])
print('RESULTADO','TODO OK' if not fails else fails); sys.exit(1 if fails else 0)
