import urllib.request, urllib.parse, json, time
say=[("fa","سلام خوبی"),("fa","من فردا ساعت ده با استاد جلسه دارم"),("fa","میشه لطفا این فرم رو امضا کنید"),("fa","آب گرم اتاقم قطع شده لطفا کسی رو بفرستید"),("fa","من به این دارو حساسیت دارم"),("fa","میخوام ویزامو تمدید کنم چه مدارکی لازمه"),("ko","내일 회의는 오후 세 시로 변경되었습니다"),("ko","이 약은 하루 세 번 식후에 드세요"),("ko","기숙사비는 다음 주까지 내셔야 합니다"),("ko","교수님은 지금 자리에 안 계세요")]
out=open("screens/online.txt","w")
for l,t in say:
    p="fa|ko" if l=="fa" else "ko|fa"
    try:
        s=time.time(); r=json.load(urllib.request.urlopen("https://api.mymemory.translated.net/get?"+urllib.parse.urlencode({"q":t,"langpair":p}),timeout=15))
        out.write(f"{t}\n   → {r['responseData']['translatedText']} [{time.time()-s:.1f}s match={r['responseData'].get('match')}]\n")
    except Exception as e: out.write(f"{t}\n   ✗ {e}\n")
