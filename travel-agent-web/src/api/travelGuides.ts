import type { ApiSchema } from '../types/api-contract';
import { request } from './client';

export type GuideSource = ApiSchema<'Source'>;
export type GuidePreview = ApiSchema<'Preview'>;
export type GuideCandidate = ApiSchema<'Candidate'>;

export function previewGuides(data: ApiSchema<'PreviewRequest'>, signal: AbortSignal) {
  return request<GuidePreview>({ url: '/travel-guides/preview', method: 'post', data, signal });
}

export function reviseGuide(
  preview: GuidePreview,
  edits: ApiSchema<'Edit'>[],
  signal: AbortSignal,
) {
  if (!preview.revision) throw new Error('预览缺少版本，请重新核对');
  const data: ApiSchema<'Resolution'> = { expectedRevision: preview.revision, edits };
  return request<GuidePreview>({
    url: '/travel-guides/' + encodeURIComponent(preview.previewId) + '/resolve',
    method: 'post',
    data,
    signal,
  });
}
