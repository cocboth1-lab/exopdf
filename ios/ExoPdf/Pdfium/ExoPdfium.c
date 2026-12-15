#include "ExoPdfium.h"
#include <string.h>

typedef struct {
    FPDF_FILEWRITE base; // must stay first: PDFium hands this pointer back to WriteBlock
    void *context;
    ExoAppend append;
} ExoWriter;

static int ExoWriteBlock(FPDF_FILEWRITE *self, const void *data, unsigned long size) {
    ExoWriter *writer = (ExoWriter *)self;
    writer->append(writer->context, data, size);
    return 1;
}

FPDF_BOOL ExoSaveDocument(FPDF_DOCUMENT document, void *context, ExoAppend append) {
    ExoWriter writer;
    memset(&writer, 0, sizeof(writer));
    writer.base.version = 1;
    writer.base.WriteBlock = ExoWriteBlock;
    writer.context = context;
    writer.append = append;
    return FPDF_SaveAsCopy(document, &writer.base, FPDF_NO_INCREMENTAL);
}

typedef struct {
    const unsigned char *data;
    unsigned long size;
} ExoBuffer;

static int ExoGetBlock(void *param, unsigned long position, unsigned char *out, unsigned long size) {
    ExoBuffer *buffer = (ExoBuffer *)param;
    if (position > buffer->size || size > buffer->size - position) return 0;
    memcpy(out, buffer->data + position, size);
    return 1;
}

FPDF_BOOL ExoLoadJpeg(FPDF_PAGEOBJECT image, const void *data, unsigned long size) {
    // LoadJpegFileInline reads the whole file during the call, so the stack buffer is safe.
    ExoBuffer buffer = { (const unsigned char *)data, size };
    FPDF_FILEACCESS access;
    memset(&access, 0, sizeof(access));
    access.m_FileLen = size;
    access.m_GetBlock = ExoGetBlock;
    access.m_Param = &buffer;
    return FPDFImageObj_LoadJpegFileInline(NULL, 0, image, &access);
}
