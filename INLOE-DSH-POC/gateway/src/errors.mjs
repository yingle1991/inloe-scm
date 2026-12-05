export class GatewayError extends Error {
  constructor(code, status, message) {
    super(message ?? code);
    this.code = code;
    this.status = status;
  }
}
