# OpenGL 纹理坐标与 Android Surface 坐标详解

## 1. OpenGL 纹理坐标（Texture Coordinates）

- **范围**：每个分量范围是 [0, 1]。
- **原点**：左下角 (0,0)，右上角 (1,1)。
- **用途**：用于在片元着色器（Fragment Shader）中采样纹理（如视频帧、图片等）。

### 纹理坐标示意图

```
(0,1)        (1,1)
  +------------+
  |            |
  |            |
  +------------+
(0,0)        (1,0)
```

---

## 2. Android Surface/Canvas 坐标

- **范围**：像素坐标，左上角为 (0,0)，右下角为 (width-1, height-1)。
- **原点**：左上角。
- **用途**：Android 的 Surface/Canvas 用于实际屏幕显示，所有 UI 控件、SurfaceView、GLSurfaceView 都遵循这个坐标系。

### Surface 坐标示意图

```
(0,0)        (width-1,0)
  +------------+
  |            |
  |            |
  +------------+
(0,height-1) (width-1,height-1)
```

---

## 3. OpenGL 顶点坐标（Vertex Coordinates）

- **范围**：[-1, 1]，原点在中心。
- **用途**：决定渲染的“几何形状”在屏幕上的位置和大小。

### 顶点坐标示意图

```
(-1,1)        (1,1)
   +------------+
   |            |
   |    (0,0)   |
   +------------+
(-1,-1)       (1,-1)
```

---

## 4. SurfaceTexture 的作用

- **SurfaceTexture** 是 Android 用于将 MediaCodec（或 Camera）解码出来的 YUV/RGB 帧，作为 OpenGL 纹理输入的桥梁。
- 它会把解码器输出的帧“写入”一个 OES（外部）纹理。
- 你在 OpenGL 里采样的就是这个纹理。

---

## 5. 纹理坐标与画面显示的关系

- **顶点坐标**决定了你要把纹理“贴”到屏幕的哪个区域。
- **纹理坐标**决定了你要采样纹理的哪一部分。
- **SurfaceTexture.getTransformMatrix** 返回的矩阵，通常会把 Y 轴翻转（因为 Android 坐标和 OpenGL 纹理坐标 Y 轴相反）。

### 例子：标准全屏四边形

```java
// 顶点坐标（全屏）
float[] VERTICES = {
    -1.0f, -1.0f, // 左下
     1.0f, -1.0f, // 右下
    -1.0f,  1.0f, // 左上
     1.0f,  1.0f, // 右上
};

// 纹理坐标（标准正向）
float[] TEX_COORDS = {
    0.0f, 0.0f, // 左下
    1.0f, 0.0f, // 右下
    0.0f, 1.0f, // 左上
    1.0f, 1.0f, // 右上
};
```

---

## 6. 为什么会“上下颠倒”？

- 如果你用的纹理坐标是
  ```
  0.0f, 1.0f, // 左下
  1.0f, 1.0f, // 右下
  0.0f, 0.0f, // 左上
  1.0f, 0.0f, // 右上
  ```
  那么你采样的其实是“倒着”的纹理。
- SurfaceTexture 默认输出的纹理本身就已经是“倒着”的（Y轴翻转），如果你再用“倒着”的纹理坐标，就会出现画面上下颠倒。

---

## 7. 正确显示一帧图像的流程

1. **MediaCodec 输出到 SurfaceTexture**
2. **SurfaceTexture 作为 OES 纹理传递给 OpenGL**
3. **OpenGL 顶点着色器/片元着色器采样纹理**
4. **使用标准纹理坐标（左下(0,0)，右上(1,1)）**
5. **SurfaceTexture.getTransformMatrix(stMatrix)** 自动处理了 Y 轴翻转
6. **画面正向显示**

---

## 8. 结论与建议

- **只要用标准的纹理坐标**（左下(0,0)，右上(1,1)），并且用 `getTransformMatrix`，画面就不会颠倒。
- **不要手动再做 Y 轴翻转**，否则会“反转两次”。
- **如果画面颠倒**，优先检查你的 `TEX_COORDS` 和是否正确使用了 `getTransformMatrix`。

---

## 参考代码片段

```java
// 推荐的标准纹理坐标
private final float[] TEX_COORDS = {
    0.0f, 0.0f, // 左下
    1.0f, 0.0f, // 右下
    0.0f, 1.0f, // 左上
    1.0f, 1.0f, // 右上
};
```

---

## 相关流程图

```mermaid
graph TD
    A[MediaCodec 输出帧到 SurfaceTexture] --> B[SurfaceTexture 作为 OES 纹理]
    B --> C[OpenGL 采样 OES 纹理]
    C --> D[使用标准纹理坐标]
    D --> E[SurfaceTexture.getTransformMatrix 处理Y翻转]
    E --> F[画面正向显示]
```

---

如需更深入的 OpenGL 坐标系、矩阵变换、或着色器代码讲解，请随时提问！ 