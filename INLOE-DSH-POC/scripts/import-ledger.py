#!/usr/bin/env python3
"""导入履约统一台账 CSV 到 MySQL 只读明细表 inloe_ledger_contract，并登记数据中台导入/质量记录。

用法（不打印、不接收明文口令；需要认证时由调用方通过 MYSQL_PWD 环境变量提供）：
  python3 scripts/import-ledger.py \
    --info-csv "/path/履约统一台账-信息公司-全量明细（1365条）.csv" \
    --digital-csv "/path/履约统一台账-数科.csv" \
    --output /tmp/ledger-import.sql
  mysql --default-character-set=utf8mb4 -h 127.0.0.1 -P 3306 -u root inloe < /tmp/ledger-import.sql

也可加 --execute 直接调用本机 mysql 客户端执行；幂等 upsert，不删除存量行。
执行前需已应用 db/migrations/20261231_ledger_contract.sql 与 db/migrations/20261232_datahub.sql。
"""
from __future__ import annotations

import argparse
import csv
import hashlib
import os
import subprocess
import sys
from datetime import date
from decimal import Decimal, InvalidOperation
from pathlib import Path

COLUMNS = [
    ("合同编号", "contract_no", "text"),
    ("合同名称", "contract_name", "text"),
    ("签约类型", "signing_type", "text"),
    ("合同总金额（元）", "total_amount", "decimal"),
    ("开闭类型", "open_closed_type", "text"),
    ("是否关联交易", "related_transaction", "bool"),
    ("收支类型", "income_expense_type", "text"),
    ("合同执行开始日期", "execution_start_date", "date"),
    ("合同执行结束日期", "execution_end_date", "date"),
    ("签约单位", "signing_unit", "text"),
    ("使用单位", "using_unit", "text"),
    ("经办人", "handler", "text"),
    ("经办人单位", "handler_unit", "text"),
    ("合同一级分类", "category1", "text"),
    ("合同二级分类", "category2", "text"),
    ("合同三级分类", "category3", "text"),
    ("创建时间", "created_date", "date"),
    ("合同状态", "contract_status", "text"),
    ("结算方式（主表）", "settlement_method", "text"),
    ("相对方名称", "counterparty_name", "text"),
    ("相对方编码", "counterparty_code", "text"),
    ("标的物名称", "subject_name", "text"),
    ("已实收金额（元）", "received_amount", "decimal"),
    ("预收账款总额（元）", "advance_receipt_total", "decimal"),
    ("预收账款余额（元）", "advance_receipt_balance", "decimal"),
    ("累计发生（收入）金额（元）", "cumulative_income_amount", "decimal"),
    ("剩余应结算（收入）金额（元）（含暂估）", "remaining_income_settlement_amount", "decimal"),
    ("累计确认金额（元）", "cumulative_confirmed_amount", "decimal"),
    ("剩余应结算金额（元）（销售不含暂估）", "remaining_sales_settlement_amount", "decimal"),
    ("累计应收金额（元）", "cumulative_receivable_amount", "decimal"),
    ("累计应收未收金额（元）", "cumulative_receivable_unreceived_amount", "decimal"),
    ("累计开票金额（元）", "cumulative_invoiced_amount", "decimal"),
    ("剩余应开票金额（元）", "remaining_invoice_amount", "decimal"),
    ("已实付金额（元）", "paid_amount", "decimal"),
    ("预付账款总额（元）", "advance_payment_total", "decimal"),
    ("预付账款余额（元）", "advance_payment_balance", "decimal"),
    ("累计发生（支出）金额（元）", "cumulative_expense_amount", "decimal"),
    ("剩余应结算（支出）金额（元）（含暂估）", "remaining_expense_settlement_amount", "decimal"),
    ("累计应付金额（元）", "cumulative_payable_amount", "decimal"),
    ("累计应付未付金额（元）", "cumulative_payable_unpaid_amount", "decimal"),
    ("已挂票未付款金额（元）", "invoiced_unpaid_amount", "decimal"),
    ("累计挂票（收票）金额（元）", "cumulative_invoiced_receipt_amount", "decimal"),
]

DATASET_ID = "ledger_contract"
TABLE = "inloe_ledger_contract"
INSERT_COLUMNS = ["company", *[db for _, db, _ in COLUMNS], "source_file"]
UPDATE_COLUMNS = [db for _, db, _ in COLUMNS] + ["source_file"]
BATCH_SIZE = 50


def sql_literal(value):
    if value is None:
        return "NULL"
    if isinstance(value, bool):
        return "1" if value else "0"
    if isinstance(value, int):
        return str(value)
    if isinstance(value, Decimal):
        return format(value, "f")
    text = str(value)
    text = text.replace("\\", "\\\\")
    text = text.replace("\0", "\\0")
    text = text.replace("\n", "\\n")
    text = text.replace("\r", "\\r")
    text = text.replace("\x1a", "\\Z")
    text = text.replace("'", "''")
    return f"'{text}'"


def parse_decimal(raw, column):
    text = raw.strip()
    if not text:
        return None
    try:
        value = Decimal(text.replace(",", ""))
    except InvalidOperation as exc:
        raise ValueError(f"{column} 不是合法金额：{raw!r}") from exc
    if not value.is_finite():
        raise ValueError(f"{column} 不是有限金额：{raw!r}")
    return value


def parse_date(raw, column):
    text = raw.strip()
    if not text:
        return None
    day = text[:10]
    try:
        parsed = date.fromisoformat(day)
    except ValueError as exc:
        raise ValueError(f"{column} 不是合法日期：{raw!r}") from exc
    return parsed.isoformat()


def parse_bool(raw, column):
    text = raw.strip().lower()
    if not text:
        return None
    if text in {"true", "1", "是", "y", "yes"}:
        return True
    if text in {"false", "0", "否", "n", "no"}:
        return False
    raise ValueError(f"{column} 不是合法布尔值：{raw!r}")


def normalize_value(raw, kind, column):
    if kind == "text":
        text = "" if raw is None else str(raw).strip()
        return text or None
    if kind == "decimal":
        return parse_decimal(raw or "", column)
    if kind == "date":
        return parse_date(raw or "", column)
    if kind == "bool":
        return parse_bool(raw or "", column)
    raise ValueError(f"未知字段类型：{kind}")


def load_csv(csv_path, company):
    path = Path(csv_path)
    if not path.is_file():
        raise ValueError(f"CSV 文件不存在：{path}")
    rows = []
    seen = set()
    with path.open("r", encoding="utf-8-sig", newline="") as handle:
        reader = csv.DictReader(handle)
        headers = set(reader.fieldnames or [])
        if "合同编号" not in headers:
            raise ValueError(f"{path.name} 缺少必需列：合同编号")
        for line_no, record in enumerate(reader, start=2):
            contract_no = (record.get("合同编号") or "").strip()
            if not contract_no:
                raise ValueError(f"{path.name} 第 {line_no} 行合同编号为空")
            if contract_no in seen:
                raise ValueError(f"{path.name} 存在重复合同编号：{contract_no}")
            seen.add(contract_no)
            values = [company]
            for header, _, kind in COLUMNS:
                raw = record.get(header, "")
                try:
                    values.append(normalize_value(raw, kind, header))
                except ValueError as exc:
                    raise ValueError(f"{path.name} 第 {line_no} 行 {exc}") from exc
            values.append(path.name)
            rows.append(values)
    return rows


def source_hash(paths):
    digest = hashlib.sha256()
    for raw_path in paths:
        path = Path(raw_path)
        digest.update(path.name.encode("utf-8"))
        digest.update(b"\0")
        with path.open("rb") as handle:
            for chunk in iter(lambda: handle.read(1024 * 1024), b""):
                digest.update(chunk)
    return digest.hexdigest()


def build_sql(rows, metadata=None):
    if not rows:
        return ""
    meta = metadata or {}
    companies = meta.get("companies") or list(dict.fromkeys(row[0] for row in rows))
    source_files = meta.get("source_files") or list(dict.fromkeys(row[-1] for row in rows))
    source_rows = len(rows)
    dataset_id = meta.get("dataset_id", DATASET_ID)
    files_label = ", ".join(source_files)[:255]
    hash_value = meta.get("source_hash", "")
    companies_sql = ", ".join(sql_literal(company) for company in companies)
    companies_json = "JSON_ARRAY(" + ", ".join(sql_literal(company) for company in companies) + ")"

    col_list = ", ".join(INSERT_COLUMNS)
    update_clause = ", ".join(f"{col} = VALUES({col})" for col in UPDATE_COLUMNS)
    statements = [
        "SET NAMES utf8mb4;",
        "INSERT INTO dh_import_job (dataset_id, source_file, source_hash, source_rows, status) "
        f"VALUES ({sql_literal(dataset_id)}, {sql_literal(files_label)}, "
        f"{sql_literal(hash_value)}, {source_rows}, 'RUNNING');",
        "SET @dh_import_job_id = LAST_INSERT_ID();",
        f"SET @dh_rows_before = (SELECT COUNT(*) FROM {TABLE} WHERE company IN ({companies_sql}));",
        "START TRANSACTION;",
    ]
    for offset in range(0, len(rows), BATCH_SIZE):
        batch = rows[offset:offset + BATCH_SIZE]
        values_sql = ",\n".join(
            "(" + ", ".join(sql_literal(value) for value in row) + ")"
            for row in batch
        )
        statements.append(
            f"INSERT INTO {TABLE} ({col_list}) VALUES\n{values_sql}\n"
            f"ON DUPLICATE KEY UPDATE {update_clause};"
        )
    statements.extend([
        f"SET @dh_rows_after = (SELECT COUNT(*) FROM {TABLE} WHERE company IN ({companies_sql}));",
        "SET @dh_inserted = GREATEST(@dh_rows_after - @dh_rows_before, 0);",
        f"SET @dh_updated = GREATEST({source_rows} - @dh_inserted, 0);",
        f"SET @dh_total_rows = (SELECT COUNT(*) FROM {TABLE});",
        f"SET @dh_null_keys = (SELECT COUNT(*) FROM {TABLE} "
        "WHERE company IS NULL OR contract_no IS NULL OR TRIM(contract_no) = '');",
        f"SET @dh_dup_keys = (SELECT COUNT(*) FROM (SELECT company, contract_no FROM {TABLE} "
        "GROUP BY company, contract_no HAVING COUNT(*) > 1) AS duplicated_keys);",
        f"SET @dh_amount_sum = (SELECT COALESCE(SUM(total_amount), 0) FROM {TABLE});",
        "UPDATE dh_dataset SET row_count = @dh_total_rows, freshness_at = CURRENT_TIMESTAMP(3), "
        f"updated_by = 'import-ledger' WHERE id = {sql_literal(dataset_id)};",
        "INSERT INTO dh_dataset_quality "
        "(dataset_id, import_job_id, row_count, duplicate_pk_count, null_key_count, amount_sum, status, detail) "
        f"VALUES ({sql_literal(dataset_id)}, @dh_import_job_id, @dh_total_rows, @dh_dup_keys, @dh_null_keys, "
        "@dh_amount_sum, CASE WHEN @dh_dup_keys = 0 AND @dh_null_keys = 0 THEN 'PASS' ELSE 'FAIL' END, "
        f"JSON_OBJECT('sourceRows', {source_rows}, 'insertedRows', @dh_inserted, "
        f"'updatedRows', @dh_updated, 'companies', {companies_json}));",
        "UPDATE dh_import_job SET inserted_rows = @dh_inserted, updated_rows = @dh_updated, "
        "failed_rows = 0, status = 'SUCCEEDED', finished_at = CURRENT_TIMESTAMP(3), error_summary = NULL "
        "WHERE id = @dh_import_job_id;",
        "COMMIT;",
    ])
    return "\n".join(statements) + "\n"


def mysql_command(args):
    return [
        "mysql", "--default-character-set=utf8mb4",
        "-h", args.mysql_host, "-P", str(args.mysql_port),
        "-u", args.mysql_user, args.mysql_database,
    ]


def mark_import_failed(args, source_rows):
    sql = (
        "UPDATE dh_import_job SET status = 'FAILED', "
        f"failed_rows = {source_rows}, error_summary = 'mysql 执行失败', "
        "finished_at = CURRENT_TIMESTAMP(3) "
        f"WHERE dataset_id = {sql_literal(DATASET_ID)} AND status = 'RUNNING' "
        "ORDER BY id DESC LIMIT 1;"
    )
    try:
        subprocess.run(
            mysql_command(args), input=sql, text=True,
            env=os.environ.copy(), stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
        )
    except OSError:
        pass


def main(argv=None):
    parser = argparse.ArgumentParser(description="导入履约台账 CSV 到 MySQL 只读明细表")
    parser.add_argument("--info-csv", help="信息公司台账 CSV 路径")
    parser.add_argument("--digital-csv", help="数科台账 CSV 路径")
    parser.add_argument("--output", help="输出 SQL 文件；缺省且未 --execute 时输出到标准输出")
    parser.add_argument("--execute", action="store_true", help="调用本机 mysql 客户端执行（口令仅从环境变量 MYSQL_PWD 读取）")
    parser.add_argument("--mysql-host", default="127.0.0.1")
    parser.add_argument("--mysql-port", default="3306")
    parser.add_argument("--mysql-user", default="root")
    parser.add_argument("--mysql-database", default="inloe")
    args = parser.parse_args(argv)

    if not args.info_csv and not args.digital_csv:
        parser.error("至少提供 --info-csv 或 --digital-csv 之一")

    try:
        all_rows = []
        summary = []
        companies = []
        source_files = []
        paths = []
        if args.info_csv:
            rows = load_csv(args.info_csv, "信息公司")
            all_rows.extend(rows)
            summary.append(f"信息公司 {len(rows)} 行")
            companies.append("信息公司")
            source_files.append(Path(args.info_csv).name)
            paths.append(args.info_csv)
        if args.digital_csv:
            rows = load_csv(args.digital_csv, "数科")
            all_rows.extend(rows)
            summary.append(f"数科 {len(rows)} 行")
            companies.append("数科")
            source_files.append(Path(args.digital_csv).name)
            paths.append(args.digital_csv)
        sql = build_sql(all_rows, {
            "dataset_id": DATASET_ID,
            "companies": companies,
            "source_files": source_files,
            "source_hash": source_hash(paths),
        })
    except (OSError, ValueError) as exc:
        print(f"导入失败：{exc}", file=sys.stderr)
        return 1

    if args.execute:
        result = subprocess.run(mysql_command(args), input=sql, text=True, env=os.environ.copy())
        if result.returncode != 0:
            mark_import_failed(args, len(all_rows))
            print("mysql 执行失败，未确认导入结果", file=sys.stderr)
            return result.returncode
        print(f"已导入：{'，'.join(summary)}（幂等 upsert，已登记 dh_import_job/dh_dataset_quality）",
              file=sys.stderr)
        return 0

    if args.output:
        Path(args.output).write_text(sql, encoding="utf-8")
        print(f"已生成 SQL：{args.output}（{'，'.join(summary)}）", file=sys.stderr)
    else:
        sys.stdout.write(sql)
        print(f"生成 SQL 完成（{'，'.join(summary)}）", file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main())
