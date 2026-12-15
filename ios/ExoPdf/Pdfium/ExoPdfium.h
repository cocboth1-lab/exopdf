// Small C helpers for the PDFium calls that take callback structs, which Swift can't build safely.
#ifndef EXO_PDFIUM_H
#define EXO_PDFIUM_H

#include "fpdfview.h"
#include "fpdf_edit.h"
#include "fpdf_save.h"
#include "fpdf_text.h"

/// Receives the saved file in pieces.
typedef void (*ExoAppend)(void *context, const void *data, unsigned long size);

/// Saves the whole document (not incremental) through `append`. Returns 0 on failure.
FPDF_BOOL ExoSaveDocument(FPDF_DOCUMENT document, void *context, ExoAppend append);

/// Puts a JPEG (kept compressed, as DCT) into an image object. Returns 0 on failure.
FPDF_BOOL ExoLoadJpeg(FPDF_PAGEOBJECT image, const void *data, unsigned long size);

#endif
