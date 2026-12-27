import sys,os,zlib,struct,zipfile
def png(w,h,rgb,mark):
    rows=b''
    for y in range(h):
        row=bytearray(bytes(rgb)*w)
        if y//40%2==0:
            for x in range(40,40+60*mark):
                if x//30%2==0 and x<w: row[3*x:3*x+3]=b'\x00\x00\x00'
        rows+=b'\x00'+bytes(row)
    c=lambda t,d: struct.pack('>I',len(d))+t+d+struct.pack('>I',zlib.crc32(t+d))
    return b'\x89PNG\r\n\x1a\n'+c(b'IHDR',struct.pack('>IIBBBBB',w,h,8,2,0,0,0))+c(b'IDAT',zlib.compress(rows,6))+c(b'IEND',b'')
root=sys.argv[1]
for t in range(1,5):
    d=f'{root}/local/Reading {t}'; os.makedirs(d,exist_ok=True)
    open(f'{d}/cover.jpg','wb').write(png(200,300,(60*t,200-40*t,120),t))
    for ch in range(1,4):
        with zipfile.ZipFile(f'{d}/ch{ch}.cbz','w') as z:
            for p in range(1,7): z.writestr(f'{p:03}.png',png(720,1100,(60*t,80+25*p,60*ch),p))
