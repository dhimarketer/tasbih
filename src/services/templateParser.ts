import type { TasbihTemplateV1 } from '../../modules/tasbih-detector';

/**
 * Parse a persisted V1 template. Templates can be full (calibrated or fully
 * auto-learned) or partial: auto-learning may lock only voice (Mic Only / no
 * face visible) or only lips (Lips Only) independently.
 */
export function parseTemplate(json: string | null | undefined): TasbihTemplateV1 | null {
  if (!json) return null;
  try {
    const parsed = JSON.parse(json) as Partial<TasbihTemplateV1>;
    if (!parsed || parsed.version !== 1) return null;
    if (!Array.isArray(parsed.audioTemplate) || !Array.isArray(parsed.lipTemplate)) return null;
    if (!Array.isArray(parsed.audioWeights) || !Array.isArray(parsed.lipWeights)) return null;
    const hasAudio = parsed.audioTemplate.length > 0;
    const hasLip = parsed.lipTemplate.length > 0;
    if (!hasAudio && !hasLip) return null;
    if (typeof parsed.durationMs !== 'number' || parsed.durationMs <= 0) return null;
    return parsed as TasbihTemplateV1;
  } catch {
    return null;
  }
}
