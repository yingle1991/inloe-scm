#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""脱敏层（闸门3）。算法与 db-reader query.py 完全一致，保证两处口径统一：
  full = 原值；band = 金额区间化 / 姓名打码 / 编码打码 / 地址保留到区；hide = 完全屏蔽。
"""
import re


def band_amount(v):
    try:
        n = float(v)
    except Exception:
        return "***"
    a = abs(n)
    if a < 10000:
        return "<1万"
    if a < 100000:
        return "1-10万"
    if a < 500000:
        return "10-50万"
    if a < 1000000:
        return "50-100万"
    if a < 5000000:
        return "100-500万"
    if a < 10000000:
        return "500万-1000万"
    return ">1000万"


def mask_person(v):
    s = str(v)
    if len(s) <= 1:
        return "*"
    if len(s) == 2:
        return s[0] + "*"
    return s[0] + "*" * (len(s) - 2) + s[-1]


def mask_middle(v):
    s = str(v)
    if len(s) <= 4:
        return "*" * len(s)
    if len(s) <= 8:
        return s[:1] + "*" * (len(s) - 2) + s[-1:]
    return s[:4] + "*" * (len(s) - 8) + s[-4:]


def keep_district(v):
    s = str(v)
    m = re.search(r"^.*?(?:市|区|县|旗|州)", s)
    if m and len(s) > len(m.group(0)):
        return m.group(0) + "***"
    return s[:6] + "***" if len(s) > 6 else "***"


def mask_value(v, typ, level):
    if v is None:
        return None
    if level == "full":
        return v
    if level == "hide":
        return "***（无权限）"
    if typ == "amount":
        return band_amount(v)
    if typ == "person":
        return mask_person(v)
    if typ == "code":
        return mask_middle(v)
    if typ == "address":
        return keep_district(v)
    return v


PHONE_RE = re.compile(r"1[3-9]\d{9}")
IDCARD_RE = re.compile(r"(?<!\d)\d{17}[\dXx](?!\d)")


def mask_note_text(text, level, patient_name=""):
    """自由文本（转写/笔记）脱敏。

    full = 原文；band = 手机号/身份证打码 + 患者姓名打码；hide = 完全屏蔽。
    医疗文本无固定列结构，用正则兜底，敏感信息外发前必须过此函数。
    """
    if text is None:
        return None
    if level == "full":
        return text
    if level == "hide":
        return "***（无权限）"
    s = str(text)
    s = PHONE_RE.sub(lambda m: m.group(0)[:3] + "****" + m.group(0)[7:], s)
    s = IDCARD_RE.sub(lambda m: m.group(0)[:4] + "***********" + m.group(0)[-2:], s)
    name = (patient_name or "").strip()
    if len(name) >= 2:
        s = re.sub(re.escape(name), mask_person(name), s)
    return s


def apply_mask(columns, rows, sensitive_columns, level):
    """按列名匹配 sensitive_columns 逐列脱敏，返回新 rows。"""
    if level == "full" or not rows:
        return rows
    idx = [(i, sensitive_columns[c]) for i, c in enumerate(columns) if c in sensitive_columns]
    if not idx:
        return rows
    out = []
    for r in rows:
        r = list(r)
        for i, typ in idx:
            if i < len(r):
                r[i] = mask_value(r[i], typ, level)
        out.append(tuple(r))
    return out
