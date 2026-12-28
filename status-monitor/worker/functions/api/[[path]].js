import worker from "../../src/index.js";

export const onRequest = (context) => {
  return worker.fetch(context.request, context.env, context);
};
