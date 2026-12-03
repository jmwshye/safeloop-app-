import { fileURLToPath } from 'node:url';
import PDFDocument from 'pdfkit';
import {
  displayTime,
  type ReportFile,
  type ReportSection,
} from './report-formats.js';

const fontPath = fileURLToPath(
  new URL('../../assets/fonts/NotoSansKR.ttf', import.meta.url),
);

export function makePdf(file: ReportFile): Promise<Buffer> {
  return new Promise((resolve, reject) => {
    const pdf = new PDFDocument({
      size: 'A4',
      margin: 40,
      bufferPages: true,
      info: { Title: file.title, Author: 'SafeLoop' },
    });
    const chunks: Buffer[] = [];
    pdf.on('data', (chunk: Buffer) => chunks.push(chunk));
    pdf.on('error', reject);
    pdf.on('end', () => resolve(Buffer.concat(chunks)));
    render(pdf, file);
    pdf.end();
  });
}

function reportSections(file: ReportFile): ReportSection[] {
  const order = ['사건 개요', '호출 전달', '119 전화 화면'];
  const priority = (title: string) =>
    order.includes(title) ? order.indexOf(title) : order.length;
  const sections =
    file.title === '사고 경위 보고서'
      ? [...file.sections].sort((a, b) => priority(a.title) - priority(b.title))
      : file.sections;
  return sections.flatMap((section) => {
    const selectColumns = (title: string, indexes: number[]) => ({
      title,
      columns: indexes.map((index) => section.columns[index]),
      rows: section.rows.map((row) => indexes.map((index) => row[index])),
    });
    if (section.title === '작업자 집계' && section.columns.length === 11) {
      return [
        selectColumns('작업자별 근로 집계', [0, 1, 2, 3, 4, 5]),
        selectColumns('작업자별 안전확인 집계', [0, 6, 7, 8, 9, 10]),
      ];
    }
    if (section.title === '근로 기록' && section.columns.length === 10) {
      return [
        selectColumns('일별 출퇴근 및 근로시간', [0, 1, 5, 6, 7, 8]),
        selectColumns('현장 정보 및 원본 기록', [0, 1, 2, 3, 4, 9]),
      ];
    }
    return [section];
  });
}

const formatAmount = new Intl.NumberFormat('ko-KR');
function cellValue(column: string, value: string | number | null | undefined) {
  if (typeof value === 'number' && column.includes('(원)'))
    return formatAmount.format(value);
  return String(value ?? '미기록');
}

function render(pdf: PDFKit.PDFDocument, file: ReportFile) {
  const left = 40;
  const width = pdf.page.width - 2 * left;
  const bottom = pdf.page.height - 64;
  let y = 40;
  pdf.font(fontPath).fillColor('#171717').strokeColor('#696969').lineWidth(0.5);

  function newPage() {
    pdf.addPage();
    y = 40;
    pdf.fontSize(9).text(file.title, left, y, { width });
    y += 20;
  }

  function rule() {
    pdf
      .moveTo(left, y)
      .lineTo(left + width, y)
      .stroke();
  }

  function rowHeight(cells: string[], widths: number[], fontSize: number) {
    pdf.fontSize(fontSize);
    return Math.max(
      22,
      ...cells.map(
        (value, index) =>
          pdf.heightOfString(value, {
            width: widths[index] - 10,
            lineGap: 1,
          }) + 10,
      ),
    );
  }

  function tableRow(cells: string[], widths: number[], heading = false) {
    let x = left;
    const height = rowHeight(cells, widths, heading ? 8.5 : 9);
    cells.forEach((text, index) => {
      const cellWidth = widths[index];
      pdf
        .rect(x, y, cellWidth, height)
        .fillAndStroke(heading ? '#ededed' : '#ffffff', '#696969');
      pdf.fillColor('#171717').text(text, x + 5, y + 5, {
        width: cellWidth - 10,
        align: heading ? 'center' : 'left',
        lineGap: 1,
      });
      x += cellWidth;
    });
    y += height;
  }

  function heading(title: string) {
    if (y + 76 > bottom) newPage();
    pdf.fontSize(11).text(title, left, y, { width });
    y += 18;
  }

  function field(label: string, value: string | number | null | undefined) {
    const cells = [label, cellValue(label, value)];
    const widths = [136, width - 136];
    if (y + rowHeight(cells, widths, 9) > bottom) newPage();
    tableRow(cells, widths);
  }

  pdf.fontSize(9).text('안전고리  /  현장 내부 기록', left, y, { width });
  y += 17;
  rule();
  pdf.fontSize(20).text(file.title, left, y + 13, { width, align: 'center' });
  pdf
    .fontSize(9)
    .text(
      '작성 시각  ' + displayTime(file.generatedAt) + ' (KST)',
      left,
      y + 46,
      { width, align: 'right' },
    );
  y += 68;

  reportSections(file).forEach((section, index) => {
    const title = index + 1 + '. ' + section.title;
    heading(title);
    if (!section.rows.length) {
      field('기록 상태', '해당 기록 없음');
    } else if (
      (section.rows.length === 1 &&
        /개요|합계|현장 집계/.test(section.title)) ||
      section.columns.length > 6 ||
      section.columns[1] === '값'
    ) {
      section.rows.forEach((row, rowIndex) => {
        if (section.columns[1] === '값') {
          field(String(row[0] ?? '항목'), row[1]);
          return;
        }
        if (section.rows.length > 1) field('기록 번호', rowIndex + 1);
        section.columns.forEach((column, columnIndex) =>
          field(column, row[columnIndex]),
        );
        if (section.rows.length > 1) y += 5;
      });
    } else {
      const weights = section.columns.map((column) =>
        /사유|내용|비고/.test(column) ? 3 : /ID|KST/.test(column) ? 1.6 : 1,
      );
      const total = weights.reduce((sum, weight) => sum + weight, 0);
      const widths = weights.map((weight) => (width * weight) / total);
      tableRow(section.columns, widths, true);
      for (const row of section.rows) {
        const cells = section.columns.map((column, i) =>
          cellValue(column, row[i]),
        );
        if (y + rowHeight(cells, widths, 9) > bottom) {
          newPage();
          heading(title + ' (계속)');
          tableRow(section.columns, widths, true);
        }
        tableRow(cells, widths);
      }
    }
    y += 16;
  });

  const photos = [
    ...(file.ppePhotos ?? []).map((photo) => ({
      ...photo,
      title: '보호구 교차 확인 사진',
    })),
    ...(file.scenePhoto
      ? [{ bytes: file.scenePhoto, title: '사고 현장 사진', caption: '' }]
      : []),
  ];
  for (const { title, caption, bytes } of photos) {
    newPage();
    heading(title);
    pdf.fontSize(9).text(caption, left, y, { width });
    pdf.image(bytes, left, pdf.y + 12, { fit: [width, 540], align: 'center' });
  }
  const { start, count } = pdf.bufferedPageRange();
  for (let page = start; page < start + count; page++) {
    pdf.switchToPage(page);
    y = bottom + 7;
    rule();
    pdf.fontSize(8).text(page - start + 1 + ' / ' + count, left, y + 5, {
      width,
      align: 'right',
    });
  }
}
