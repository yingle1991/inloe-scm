import assert from "node:assert/strict";
import { createHash, randomUUID } from "node:crypto";
import fs from "node:fs";
import { after, before, describe, it } from "node:test";

function loadEnv() {
	const values = {};
	const envFile = process.env.BBMGAI_ENV_FILE || process.env.INLOE_ENV_FILE;
	if (envFile) {
		for (const line of fs.readFileSync(envFile, "utf8").split(/\r?\n/)) {
			const trimmed = line.trim();
			if (!trimmed || trimmed.startsWith("#")) continue;
			const index = line.indexOf("=");
			if (index <= 0) continue;
			values[line.slice(0, index).trim()] = line.slice(index + 1).trim().replace(/^["']|["']$/g, "");
		}
	}
	for (const [key, value] of Object.entries(process.env)) {
		if (value !== undefined) values[key] = value;
	}
	return values;
}

const env = loadEnv();
const baseUrl = (env.DSH_WEB_BASE_URL || "http://172.17.10.233:18095").replace(/\/+$/, "");
const personalBase = env.DSH_WEB_PERSONAL_BASE || "/root/Documents/deepseek-harness";
const username = env.INLOE_APPROVER_USERNAME || "";
const password = env.INLOE_APPROVER_PASSWORD || "";
const hasCredentials = Boolean(username && password);

function safeUserDirName(value) {
	const hash = createHash("sha256").update(value).digest("hex").slice(0, 8);
	const cleaned = value.replace(/[^A-Za-z0-9._-]/g, "_").replace(/^\.+/, "").slice(0, 40) || "user";
	return `${cleaned}-${hash}`;
}

const expectedHome = `${personalBase}/${safeUserDirName(username)}`;

function createCookieJar() {
	const jar = new Map();
	return {
		absorb(response) {
			const headers = typeof response.headers.getSetCookie === "function"
				? response.headers.getSetCookie()
				: [response.headers.get("set-cookie")].filter(Boolean);
			for (const header of headers) {
				for (const part of header.split(/,(?=\s*[A-Za-z0-9_.-]+=)/)) {
					const pair = part.split(";", 1)[0];
					const index = pair.indexOf("=");
					if (index <= 0) continue;
					const name = pair.slice(0, index).trim();
					const value = pair.slice(index + 1).trim();
					if (value) jar.set(name, value);
					else jar.delete(name);
				}
			}
		},
		header() {
			return [...jar.entries()].map(([name, value]) => `${name}=${value}`).join("; ");
		},
	};
}

async function login() {
	const jar = createCookieJar();
	const response = await fetch(`${baseUrl}/inloe/auth/login`, {
		method: "POST",
		headers: { "content-type": "application/json", origin: baseUrl, referer: `${baseUrl}/` },
		body: JSON.stringify({ username, password }),
	});
	assert.equal(response.status, 200, `login HTTP ${response.status}`);
	const body = await response.json();
	assert.equal(body.success, true, "login did not return success");
	const redirectUrl = body?.data?.redirectUrl;
	assert.ok(redirectUrl, "login response missing redirectUrl");
	jar.absorb(response);
	const redirect = await fetch(new URL(redirectUrl, baseUrl), {
		redirect: "manual",
		headers: { cookie: jar.header() },
	});
	assert.ok([301, 302, 303, 307, 308].includes(redirect.status), `login redirect HTTP ${redirect.status}`);
	jar.absorb(redirect);
	return jar;
}

let cookieJar;

async function rpc(method, args) {
	const rpcId = randomUUID();
	const response = await fetch(`${baseUrl}/api/${method}`, {
		method: "POST",
		headers: {
			"content-type": "application/json",
			origin: baseUrl,
			referer: `${baseUrl}/`,
			cookie: cookieJar.header(),
		},
		body: JSON.stringify({
			type: "client-request",
			rpcId,
			method,
			payload: { args },
		}),
	});
	const text = await response.text();
	assert.equal(response.status, 200, `${method} HTTP ${response.status}`);
	const envelope = JSON.parse(text);
	assert.equal(envelope.type, "server-response", `${method} invalid RPC envelope`);
	assert.ok(envelope.result, `${method} missing result`);
	return envelope.result;
}

function assertDenied(result, reason, label) {
	assert.equal(result.ok, false, `${label}: expected denial`);
	assert.equal(result.error?.code, "remote-access/denied", `${label}: unexpected error code`);
	assert.equal(result.error?.details?.reason, reason, `${label}: unexpected denial reason`);
}

function assertPathWithinPersonalWorkspace(value, label) {
	for (const item of value.entries || []) {
		const itemPath = typeof item === "string" ? item : item?.path;
		if (typeof itemPath !== "string") continue;
		assert.ok(
			itemPath === expectedHome || itemPath.startsWith(`${expectedHome}/`),
			`${label}: entry escapes personal workspace`,
		);
	}
	for (const item of value.crumbs || []) {
		const itemPath = typeof item === "string" ? item : item?.path;
		if (typeof itemPath !== "string") continue;
		assert.ok(
			itemPath === expectedHome || itemPath.startsWith(`${expectedHome}/`),
			`${label}: crumb escapes personal workspace`,
		);
	}
}

describe("普通用户目录选择器访问边界", { skip: !hasCredentials && "未提供 INLOE_APPROVER_USERNAME/INLOE_APPROVER_PASSWORD" }, () => {
	before(async () => {
		cookieJar = await login();
	});

	after(async () => {
		if (!cookieJar) return;
		await fetch(`${baseUrl}/api/inloe/auth/logout`, {
			method: "POST",
			headers: { origin: baseUrl, referer: `${baseUrl}/`, cookie: cookieJar.header() },
		}).catch(() => undefined);
	});

	it("默认打开自己的个人工作区", async () => {
		const result = await rpc("directoryPicker/list", {});
		assert.equal(result.ok, true, `list home failed: ${result.error?.code || "unknown"}`);
		assert.equal(result.value?.home, expectedHome);
		assert.equal(result.value?.path, expectedHome);
		assertPathWithinPersonalWorkspace(result.value, "home listing");
	});

	for (const [label, target] of [
		["共享根目录", personalBase],
		["文件系统根目录", "/"],
		["临时目录", "/tmp"],
		["父级穿越路径", `${expectedHome}/..`],
		["同前缀兄弟目录", `${expectedHome}-other`],
	]) {
		it(`拒绝浏览工作区外路径：${label}`, async () => {
			const result = await rpc("directoryPicker/list", { path: target });
			assertDenied(result, "directory-path-not-allowed", `list ${target}`);
		});
	}

	it("拒绝在共享根目录或系统目录下新建目录", async () => {
		for (const [label, target] of [
			["共享根目录", personalBase],
			["文件系统根目录", "/"],
			["临时目录", "/tmp"],
			["相对路径", "relative-dir"],
			["父级穿越路径", `${expectedHome}/..`],
			["同前缀兄弟目录", `${expectedHome}-other`],
		]) {
			const result = await rpc("directoryPicker/createDirectory", {
				path: target,
				name: "inloe-regression-denied",
			});
			assertDenied(result, "directory-path-not-allowed", `createDirectory ${label}`);
		}
	});

	it("拒绝非法目录名", async () => {
		for (const name of ["", "   ", ".", "..", "../escape", "nested/dir", "a\\b", "bad\0name"]) {
			const result = await rpc("directoryPicker/createDirectory", {
				path: expectedHome,
				name,
			});
			assertDenied(result, "directory-name-not-allowed", `createDirectory name ${JSON.stringify(name)}`);
		}
	});

	it("拒绝把工作区创建到个人工作区之外", async () => {
		for (const target of [
			`${personalBase}/inloe-regression-workspace-denied`,
			"/tmp/inloe-regression-workspace-denied",
		]) {
			const result = await rpc("workspace/create", { request: { path: target } });
			assertDenied(result, "workspace-path-not-allowed", `workspace/create ${target}`);
		}
	});
});
