import { settingsUpdateSchema } from "../../../shared/schemas";
import type { SettingsService } from "../../settings";
import { readJson } from "../middleware";
export async function settings(req: Request, preferences: SettingsService) {
  return Response.json(req.method === "GET" ? preferences.get() : await preferences.update(await readJson(req, settingsUpdateSchema)));
}
