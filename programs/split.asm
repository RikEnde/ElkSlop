\ SPDX-FileCopyrightText: 2026 The Elkslop contributors
\ SPDX-License-Identifier: BSD-3-Clause

\ MODE 4 has two colours, but this shows seven pairs of them on one screen, in
\ bands across it, by changing the palette as the picture is drawn. CALL
\ installs it and returns to BASIC, which carries on as usual underneath.
\
\   CALL &E00     installs it; the same again removes it. BREAK also removes
\                 it, and it must then be loaded again.
\
\ It shows in MODE 4. In other modes it waits. It sits at &0E00 and moves PAGE
\ up out of its way, so it is not for a machine with a Plus 3. It stops while
\ the tape runs.
\
\ The Electron has no timer to interrupt at a chosen line. The ULA interrupts
\ twice a frame: at line 100, halfway down, and at the end of the picture. So
\ at line 100 this waits, counting cycles, and changes the palette as each band
\ is reached; at the end of the picture it puts back the OS's palette for the
\ top band, so VDU 19 still works there.
\
\ In MODE 4 the CPU reads RAM at 1 MHz, so code here takes 1 microsecond a
\ cycle, and a line of the picture is exactly 64 cycles. The interrupt arrives
\ only once the instruction under way has finished, so the timing shifts by a
\ few cycles from frame to frame. Each change is made in the gap between two
\ lines, while nothing is shown, which has room for that. But the OS turns
\ interrupts off for a moment now and then, to print or to read TIME: if line
\ 100 comes then, the bands start a line or two late for that one frame.
\
\ The waiting costs CPU time: from line 100 until the last band, 7.9 ms of
\ every 20 ms frame. BASIC runs about 40% slower. A table with its last band
\ higher up costs less.

osbyte = &FFF4
irq1v = &0204
interruptMask = &025B       \ What the OS listens to. &70: the tape, if running
screenMode = &0355          \ The OS's current mode
osPalette = &0804           \ The OS's copy of the palette registers

ulaStatus = &FE00           \ Bit 2: the end of the picture. Bit 3: line 100
palette = &FE08             \ In MODE 4, &FE08 and &FE09 hold both colours

black = 0 : red = 1 : green = 2 : yellow = 3
blue = 4 : magenta = 5 : cyan = 6 : white = 7

firstLine = 102            \ The line the first change is made for: it is made
                            \ just before, in the gap at the end of line 101
settle = 9                  \ Moves every change along the line, 5 cycles a step

P% = &0E00
.start
    LDA irq1v               \ Installed already?
    CMP #interrupt MOD 256 : BNE install
    LDA irq1v+1
    CMP #interrupt DIV 256 : BNE install

    SEI                     \ Then remove it
    LDA oldIrq : STA irq1v
    LDA oldIrq+1 : STA irq1v+1
    LDA osPalette : STA palette
    LDA osPalette+1 : STA palette+1
    CLI
    RTS

.install
    JSR prepare
    SEI
    LDA irq1v : STA oldIrq
    LDA irq1v+1 : STA oldIrq+1
    LDA #interrupt MOD 256 : STA irq1v
    LDA #interrupt DIV 256 : STA irq1v+1
    CLI

    LDX #0                  \ Type the commands that make room, as if at the
.typeNext                   \ keyboard; BASIC reads them once this returns
    TXA : PHA
    LDY commands,X
    LDX #0
    LDA #138 : JSR osbyte
    PLA : TAX
    INX : CPX #commandsEnd-commands : BNE typeNext
    RTS

.commands
    EQUS "PAGE=&1000" : EQUB 13     \ Must be past the end of this program
    EQUS "NEW" : EQUB 13
    EQUS "MODE4" : EQUB 13
.commandsEnd

\ ---- The interrupt handler. The OS has saved A already. Line 100 is dealt with
\ before the OS sees it, so the time from the interrupt to the first change is
\ always the same.

.interrupt
    LDA screenMode : CMP #4 : BNE passOn
    LDA ulaStatus : AND #8 : BNE midway
    LDA ulaStatus : AND #4 : BEQ passOn
    LDA osPalette : STA palette : STA timing+1  \ The end of the picture: the
    LDA osPalette+1 : STA palette+1 : STA timing+2  \ top band, the OS's colours
.passOn
    JMP (oldIrq)

.midway
    LDA interruptMask : AND #&70 : BNE passOn
    TXA : PHA
    TYA : PHA
    LDX #settle
.settling
    DEX : BNE settling
    LDY #0                  \ The top band again, for firstLine: nothing changes,
                            \ but the rest are timed from here

\ Each time round, from one change to the next, takes 64 cycles a line, as long
\ as the bands are at least 2 lines apart. No branch here or table read may
\ cross a page, which would add a cycle.
.nextBand
    LDA timing+1,Y : STA palette        \ 4 + 4 cycles
    LDA timing+2,Y : STA palette+1      \ 4 + 4
    INY : INY : INY                     \ 6
    LDA timing,Y : BEQ bandsDone        \ 4 + 2: the lines to the next band
    STA count                           \ 4
    DEC count : BEQ lastLine            \ 6 + 2
.waitLine                               \ 64 cycles each, 63 for the last
    LDX #10
.waitCycles
    DEX : BNE waitCycles                \ 10 * 5 - 1
    NOP : NOP                           \ 4
    DEC count : BNE waitLine            \ 6 + 3
.lastLine                               \ What is left of the last line
    LDX #3
.waitLast
    DEX : BNE waitLast                  \ 3 * 5 - 1
    BIT &00 : BIT &00                   \ 6
    JMP nextBand                        \ 3

.bandsDone
    PLA : TAY
    PLA : TAX
    JMP (oldIrq)

\ ---- Turns the table of bands below into the palette registers' values.
\ The ULA wires the colours to the register bits in an odd order; for colours
\ 0 and 1 in MODE 4, with each bit inverted:
\   &FE08: bit 6 blue 1, bit 4 blue 0, bit 2 green 1
\   &FE09: bit 4 green 0, bit 2 red 1, bit 0 red 0

.prepare
    LDX #0                  \ Reads the bands
    LDY #3                  \ Writes the timing, after the top band's
    LDA #firstLine : STA previous
.prepareBand
    LDA bands,X : BEQ prepared
    SEC : SBC previous : STA timing,Y   \ The lines since the band before
    LDA bands,X : STA previous

    LDA bands+1,X : AND #4              \ Background blue to bit 4
    ASL A : ASL A : STA bits
    LDA bands+2,X : AND #2              \ Text green to bit 2
    ASL A : ORA bits : STA bits
    LDA bands+2,X : AND #4              \ Text blue to bit 6
    ASL A : ASL A : ASL A : ASL A : ORA bits
    EOR #&FF : STA timing+1,Y

    LDA bands+1,X : AND #2              \ Background green to bit 4
    ASL A : ASL A : ASL A : STA bits
    LDA bands+1,X : AND #1              \ Background red to bit 0
    ORA bits : STA bits
    LDA bands+2,X : AND #1              \ Text red to bit 2
    ASL A : ASL A : ORA bits
    EOR #&FF : STA timing+2,Y

    INX : INX : INX
    INY : INY : INY
    JMP prepareBand
.prepared
    LDA #0 : STA timing,Y
    RTS

\ The line each band starts on, at least 2 below the last, in order; then its
\ background and its text. Above the first, the top band has the OS's colours.
.bands
    EQUB 104, red, yellow
    EQUB 128, blue, white
    EQUB 152, black, green
    EQUB 176, magenta, white
    EQUB 200, cyan, black
    EQUB 224, yellow, blue
    EQUB 0

.oldIrq EQUW 0
.count EQUB 0
.previous EQUB 0
.bits EQUB 0

\ For each band: the lines from the one before, then &FE08 and &FE09. The top
\ band's colours are filled in at the end of each picture. It ends with 0.
.timing
