import type { Area } from 'react-easy-crop';

function loadImage(src: string): Promise<HTMLImageElement> {
  return new Promise((resolve, reject) => {
    const image = new Image();
    image.onload = () => resolve(image);
    image.onerror = () => reject(new Error('图片加载失败，请重新选择'));
    image.src = src;
  });
}

/**
 * 把裁剪区域画到 512×512 的白色画布并导出 JPEG（V41）。
 *
 * 为什么用 canvas 而不是把裁剪参数传给服务端：服务端只需要一张方图，浏览器本来就有像素数据，
 * 在本地裁完再传能显著缩小请求体（手机原图常见 5–10MB），也避免服务端再引入图像裁剪依赖。
 */
export async function cropImageToBlob(src: string, area: Area): Promise<Blob> {
  const image = await loadImage(src);
  const canvas = document.createElement('canvas');
  canvas.width = 512;
  canvas.height = 512;
  const context = canvas.getContext('2d');
  if (!context) {
    throw new Error('当前浏览器不支持图片裁剪');
  }
  context.fillStyle = '#ffffff';
  context.fillRect(0, 0, canvas.width, canvas.height);
  context.drawImage(
    image,
    area.x,
    area.y,
    area.width,
    area.height,
    0,
    0,
    canvas.width,
    canvas.height,
  );
  return new Promise((resolve, reject) => {
    canvas.toBlob(
      (blob) => (blob ? resolve(blob) : reject(new Error('图片处理失败，请重试'))),
      'image/jpeg',
      0.9,
    );
  });
}
