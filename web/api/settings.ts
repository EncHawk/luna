import { z } from "zod";
import { modelChoiceSchema, settingsSchema } from "../../shared/schemas";
import type { SettingsUpdate } from "../../shared/types";
import { request } from "./client";
export const settingsApi = {
  get: (signal?: AbortSignal) => request("/api/settings", settingsSchema, signal),
  models: (signal?: AbortSignal) => request("/api/settings/models", z.array(modelChoiceSchema), signal),
  update: (patch: SettingsUpdate, signal?: AbortSignal) => request("/api/settings", settingsSchema, signal, patch, "PUT"),
};
