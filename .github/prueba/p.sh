set -x
P=co.mivibra.tv
shot(){ adb exec-out screencap -p > /tmp/$1.png; convert /tmp/$1.png -resize 640x -quality 45 /tmp/$1.jpg; echo "SHOT $1 $(base64 -w0 /tmp/$1.jpg)"; }
k(){ for x in "$@"; do adb shell input keyevent $x; sleep .7; done; }
foco(){ echo "FOCO $1: $(adb shell dumpsys window | grep -m1 mCurrentFocus)"; }
adb root; sleep 3
adb install -r app.apk
adb shell am start -n $P/.MainActivity; sleep 15; foco inicio-web; adb shell am force-stop $P
U=$(adb shell stat -c %u /data/data/$P | tr -d '\r')
cat > nat.xml <<'X'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map><string name="lists">[{"id":"a","name":"Rapida","type":"m3u","url":"http://10.0.2.2:8000/l1.m3u"},{"id":"b","name":"Lenta","type":"m3u","url":"http://10.0.2.2:8000/l2.m3u"}]</string></map>
X
adb push nat.xml /data/data/$P/shared_prefs/nat.xml; adb shell chown $U:$U /data/data/$P/shared_prefs/nat.xml; adb shell restorecon -R /data/data/$P
adb logcat -c
adb shell am start -n $P/.nat.NatActivity; sleep 40; shot 1inicio; foco inicio
sleep 45; R(){ adb shell am force-stop $P; sleep 1; adb shell am start -n $P/.nat.NatActivity; sleep 11; }
R; shot 1inicio
k 20 20 20 20 20 20 23; sleep 3; shot 2mas
k 23; sleep 4; shot 3masprimero; k 4; sleep 2; shot 4masvolver; k 4; sleep 2; shot 5inicio
R; k 20 20 20 23; sleep 6; k 22 20; shot 5pelis; k 23; sleep 4; shot 6pelicula
k 23; sleep 80; foco video; k 4; sleep 4; shot 7continuar
k 22; sleep 1; shot 8boton2; k 22 22 22; sleep 1; shot 9boton5; k 20; sleep 2; shot 10parecidos
R; k 20 20 20 20 23; sleep 6; k 22 20 23; sleep 4; shot 11serie
k 20; sleep 1; shot 12abajo; k 20 22; sleep 1; shot 13capitulo
k 23; sleep 80; k 4; sleep 4; shot 14visto
R; shot 15inicio2; k 20 20 20 20 20 20 23; sleep 3; k 20 23; sleep 12; shot 16musica; k 4 ; sleep 1
D=$(adb shell ls /data/data/$P/databases | tr -d '\r' | grep -m1 -iE "nat.*db$|^nat")
q(){ adb shell "sqlite3 /data/data/$P/databases/$D \"$1\"" | tr '\r\n' '  '; echo; }
echo "FOCO DB $D antes: $(q 'select list,count(*) from items group by list')"
adb shell am force-stop $P; curl -s localhost:8000/corta; q "update meta set v='0' where k='ts:a'"; adb logcat -c
R; sleep 25; echo "FOCO lista cortada: $(q 'select list,count(*) from items group by list') err: $(q "select v from meta where k='err:a'")"; echo "FOCO caps dobles: $(q 'select count(*) from (select 1 from eps group by sid,season,ep,url having count(*)>1)')"
adb shell am force-stop $P; sed -i 's/,{"id":"b".*}\]/]/' nat.xml; cat nat.xml; adb push nat.xml /data/data/$P/shared_prefs/nat.xml; adb shell chown $U:$U /data/data/$P/shared_prefs/nat.xml; adb shell restorecon -R /data/data/$P
adb shell am start -n $P/.nat.NatActivity; sleep 225; echo "FOCO lista quitada: $(q 'select list,count(*) from items group by list')"
adb shell dumpsys meminfo $P | grep -E "TOTAL|Java Heap|Native Heap" | head
echo ==ERRORES; adb logcat -d | grep -E "FATAL|E AndroidRuntime|ANR in|MiVibra |Skipped [0-9]{3,}|was already used|OutOfMemory" | head -60
adb shell ls -la /data/data/$P/files/crash.txt; adb shell cat /data/data/$P/files/crash.txt
true
