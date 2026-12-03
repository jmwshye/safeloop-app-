import { BadRequestException } from '@nestjs/common';
import sharp from 'sharp';

export async function sanitizeSiteImage(bytes: Buffer) {
  try {
    const input = sharp(bytes, {
      limitInputPixels: 24_000_000,
      failOn: 'error',
    });
    const { format, pages } = await input.metadata();
    if (!['jpeg', 'png', 'webp'].includes(format ?? '') || (pages ?? 1) > 1)
      throw new Error();
    const { data, info } = await input
      .rotate()
      .resize({
        width: 2048,
        height: 2048,
        fit: 'inside',
        withoutEnlargement: true,
      })
      .flatten({ background: 'white' })
      .png()
      .toBuffer({ resolveWithObject: true });
    return { bytes: data, pixelWidth: info.width, pixelHeight: info.height };
  } catch {
    throw new BadRequestException(
      'JPG·PNG·WebP 형식의 한 장짜리 이미지을 올려 주세요.',
    );
  }
}
