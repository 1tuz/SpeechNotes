import { describe, it, expect } from 'vitest';
import { fileKind } from './file-kind';
describe('file import', () => {
  it('identifies audio and video files even when their MIME type is missing', () => {
    expect(fileKind('meeting.M4A', '')).toBe('audio');
    expect(fileKind('voice.opus', 'application/octet-stream')).toBe('audio');
    expect(fileKind('clip.mp4', '')).toBe('video');
  });
  it('prefers a specific MIME type over misleading extensions', () => {
    expect(fileKind('recording.txt', 'audio/wav')).toBe('audio');
    expect(fileKind('photo.jpeg', 'image/jpeg')).toBe('image');
    expect(fileKind('unknown.bin', '')).toBe('unsupported');
  });
});
