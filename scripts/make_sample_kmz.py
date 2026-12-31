#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""生成带图片标注的示例 KMZ（doc.kml + icons/*.png），用于验证图标显示。
   纯标准库实现，不依赖 Pillow。"""
import math
import os
import struct
import zipfile
import zlib

W = H = 64


def canvas():
    return [[(0, 0, 0, 0) for _ in range(W)] for _ in range(H)]


def put(px, x, y, color):
    if 0 <= x < W and 0 <= y < H:
        px[y][x] = color


def disc(px, cx, cy, r, color, stroke=0):
    for y in range(H):
        for x in range(W):
            d = math.hypot(x - cx, y - cy)
            if d <= r:
                if stroke and d < r - stroke:
                    continue
                put(px, x, y, color)


def ring(px, cx, cy, r_out, r_in, color):
    for y in range(H):
        for x in range(W):
            d = math.hypot(x - cx, y - cy)
            if r_in <= d <= r_out:
                put(px, x, y, color)


def rect(px, x0, y0, x1, y1, color):
    for y in range(y0, y1 + 1):
        for x in range(x0, x1 + 1):
            put(px, x, y, color)


def encode_png(px):
    raw = b""
    for row in px:
        raw += b"\x00" + b"".join(bytes(p) for p in row)

    def chunk(tag, data):
        return (
            struct.pack(">I", len(data))
            + tag
            + data
            + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)
        )

    return (
        b"\x89PNG\r\n\x1a\n"
        + chunk(b"IHDR", struct.pack(">IIBBBBB", W, H, 8, 6, 0, 0, 0))
        + chunk(b"IDAT", zlib.compress(raw, 9))
        + chunk(b"IEND", b"")
    )


def icon_station():
    """蓝色圆形台站图标：白边 + 中心白点"""
    px = canvas()
    disc(px, 32, 32, 27, (255, 255, 255, 255))
    disc(px, 32, 32, 23, (0, 137, 123, 255))
    disc(px, 32, 32, 9, (255, 255, 255, 255))
    disc(px, 32, 32, 5, (0, 137, 123, 255))
    return encode_png(px)


def icon_warning():
    """橙色告警图标：感叹号"""
    px = canvas()
    disc(px, 32, 32, 27, (255, 255, 255, 255))
    disc(px, 32, 32, 23, (255, 109, 0, 255))
    rect(px, 29, 15, 34, 35, (255, 255, 255, 255))
    disc(px, 31, 44, 3, (255, 255, 255, 255))
    return encode_png(px)


KML = """<?xml version="1.0" encoding="UTF-8"?>
<kml xmlns="http://www.opengis.net/kml/2.2">
  <Document>
    <name>示例台站（带图片标注）</name>
    <Style id="station">
      <IconStyle>
        <scale>1.0</scale>
        <Icon><href>icons/station.png</href></Icon>
      </IconStyle>
    </Style>
    <Style id="warning">
      <IconStyle>
        <scale>1.15</scale>
        <Icon><href>icons/warning.png</href></Icon>
      </IconStyle>
    </Style>
    <StyleMap id="station-map">
      <Pair><key>normal</key><styleUrl>#station</styleUrl></Pair>
      <Pair><key>highlight</key><styleUrl>#station</styleUrl></Pair>
    </StyleMap>

    <Placemark>
      <name>NJ-001 南京基准台</name>
      <description>海拔 42m，运行正常</description>
      <styleUrl>#station-map</styleUrl>
      <ExtendedData>
        <Data name="code"><value>NJ-001</value></Data>
      </ExtendedData>
      <Point><coordinates>118.7969,32.0603,42</coordinates></Point>
    </Placemark>

    <Placemark>
      <name>NJ-002 栖霞台</name>
      <description>设备告警，待巡检</description>
      <styleUrl>#warning</styleUrl>
      <Point><coordinates>118.9093,32.1182,0</coordinates></Point>
    </Placemark>

    <Placemark>
      <name>NJ-003 江宁台</name>
      <description>内联样式图标（相对路径 icons/station.png）</description>
      <Style>
        <IconStyle>
          <scale>0.9</scale>
          <Icon><href>icons/station.png</href></Icon>
        </IconStyle>
      </Style>
      <Point><coordinates>118.8500,31.9530,0</coordinates></Point>
    </Placemark>

    <Placemark>
      <name>巡检路线</name>
      <LineString>
        <coordinates>118.7969,32.0603,0 118.8500,31.9530,0 118.9093,32.1182,0</coordinates>
      </LineString>
    </Placemark>

    <Placemark>
      <name>重点巡检区</name>
      <Polygon>
        <outerBoundaryIs>
          <LinearRing>
            <coordinates>118.78,32.02,0 118.82,32.02,0 118.82,32.09,0 118.78,32.09,0 118.78,32.02,0</coordinates>
          </LinearRing>
        </outerBoundaryIs>
      </Polygon>
    </Placemark>
  </Document>
</kml>
"""

if __name__ == "__main__":
    out = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "示例台站-带图标.kmz")
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("doc.kml", KML.encode("utf-8"))
        z.writestr("icons/station.png", icon_station())
        z.writestr("icons/warning.png", icon_warning())
    print("written", os.path.abspath(out), os.path.getsize(out), "bytes")
