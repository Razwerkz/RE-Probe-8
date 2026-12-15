package com.redline.reprobe8.camera

data class ProjectedScreenPoint(
    val xNdc: Float,
    val yNdc: Float,
    val zNdc: Float,
    val clipW: Float,
)

fun multiplyMatrices4x4(a: FloatArray, b: FloatArray): FloatArray {
    require(a.size >= 16 && b.size >= 16) { "Matrices must have 16 elements." }
    val result = FloatArray(16)
    for (column in 0 until 4) {
        for (row in 0 until 4) {
            var sum = 0f
            for (k in 0 until 4) {
                sum += a[k * 4 + row] * b[column * 4 + k]
            }
            result[column * 4 + row] = sum
        }
    }
    return result
}

fun cameraRayPoint(poseMatrix: FloatArray, distanceMeters: Float): FloatArray? {
    if (poseMatrix.size < 16) return null
    return floatArrayOf(
        poseMatrix[12] - poseMatrix[8] * distanceMeters,
        poseMatrix[13] - poseMatrix[9] * distanceMeters,
        poseMatrix[14] - poseMatrix[10] * distanceMeters,
    )
}

fun projectWorldPoint(
    world: FloatArray,
    viewProjection: FloatArray,
): ProjectedScreenPoint? {
    if (world.size < 3 || viewProjection.size < 16) return null
    val x = world[0]
    val y = world[1]
    val z = world[2]
    val clipX = viewProjection[0] * x + viewProjection[4] * y + viewProjection[8] * z + viewProjection[12]
    val clipY = viewProjection[1] * x + viewProjection[5] * y + viewProjection[9] * z + viewProjection[13]
    val clipZ = viewProjection[2] * x + viewProjection[6] * y + viewProjection[10] * z + viewProjection[14]
    val clipW = viewProjection[3] * x + viewProjection[7] * y + viewProjection[11] * z + viewProjection[15]
    if (!clipW.isFinite() || clipW <= 0.0001f) return null
    val ndcX = clipX / clipW
    val ndcY = clipY / clipW
    val ndcZ = clipZ / clipW
    if (!ndcX.isFinite() || !ndcY.isFinite() || !ndcZ.isFinite()) return null
    return ProjectedScreenPoint(xNdc = ndcX, yNdc = ndcY, zNdc = ndcZ, clipW = clipW)
}
