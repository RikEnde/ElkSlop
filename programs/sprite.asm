\ SPDX-FileCopyrightText: 2026 The Elkslop contributors
\ SPDX-License-Identifier: BSD-3-Clause

\ A sprite that lives in the interrupt handler. CALL installs it and returns to
\ BASIC, which carries on as if nothing had happened: type, LIST and RUN, and
\ steer the sprite over it all with the arrow keys or a joystick on a Plus 1.
\ The arrow keys still edit, with COPY, as they always do.
\
\   CALL &E00     installs it; the same again removes it. BREAK also removes
\                 it, and it must then be loaded again.
\
\ It shows in MODE 1. In other modes it waits. It sits at &0E00, where BASIC
\ programs normally start, and moves PAGE up out of its way. So it is not for a
\ machine with a Plus 3, whose disc system uses that memory. It stands still, or
\ goes away, while the tape runs: tape bytes can't wait for it to be drawn.
\
\ A hardware sprite floats above the screen. This one is drawn into the same
\ memory that BASIC prints on, so it hooks three vectors:
\   IRQ1V  50 times a second, at the end of the picture: move the sprite.
\   WRCHV  before each character is printed: take the sprite off if the text,
\          the cursor or scrolling would meet it. The next interrupt puts it
\          back.
\   REMV   as a key leaves the keyboard buffer: if it is an arrow or COPY, take
\          the sprite off while the OS moves the cursor, which it does without
\          going through WRCHV.
\ The OS flashes the cursor by itself, which shows in front of the sprite.
\
\ The sprite is too big to take off and draw again in one frame. So it never
\ goes away to move: it slides. Each byte of the screen changes straight from
\ the old picture to the new one. It moves by whole bytes, 4 pixels, every
\ second frame, in one direction at a time; diagonally, it takes turns.

osbyte = &FFF4
irq1v = &0204
wrchv = &020E
remv = &022C
romNumber = &F4             \ The OS's copy of the ROM paged in
irqA = &FC                  \ Where the OS keeps A during an interrupt
interruptMask = &025B       \ What the OS listens to. &70: the tape, if running
vduQueue = &026A            \ Not 0 while a VDU command waits for more bytes
vduStatus = &D0             \ Bit 5: text at the graphics cursor. Bit 6: copying
windowRight = &030A         \ The text window's last column
textColumn = &0318          \ The text cursor
textRow = &0319
screenStart = &0350         \ The OS's address of the top left; scrolling moves it
screenMode = &0355          \ The OS's current mode

ulaStatus = &FE00           \ Bit 2: the end of the picture
ulaRom = &FE05              \ Pages a ROM, or the keyboard, in at &8000
adc = &FC70                 \ Plus 1: write a channel to start, read the result
adcStatus = &FC72           \ Plus 1: bit 6 is set while converting

width = 6                   \ The sprite in bytes, of 4 pixels each
height = 40                 \ and lines
size = 240                  \ width * height; one byte must be able to count it
step = 4                    \ Lines it moves up or down at a time
stepSize = 24               \ and the bytes in those lines
xMax = 80-width             \ x counts bytes across, y lines down
yMax = 256-height

left = 1 : right = 2 : up = 4 : down = 8

line = &8E                  \ The only zero page used, and it is put back after
                            \ each use, so programs can use it too

P% = &0E00
.start
    LDA irq1v               \ Installed already?
    CMP #interrupt MOD 256 : BNE install
    LDA irq1v+1
    CMP #interrupt DIV 256 : BNE install

    SEI                     \ Then remove it
    JSR takeOff
    LDA oldIrq : STA irq1v
    LDA oldIrq+1 : STA irq1v+1
    LDA oldPrint : STA wrchv
    LDA oldPrint+1 : STA wrchv+1
    LDA oldRemove : STA remv
    LDA oldRemove+1 : STA remv+1
    CLI
    RTS

.install
    JSR prepare
    JSR findPlus1
    LDA #37 : STA x
    LDA #108 : STA y
    LDA #0 : STA drawn : STA printing : STA owed : STA editing : STA held
    STA phase : STA turn
    SEI
    LDA irq1v : STA oldIrq
    LDA irq1v+1 : STA oldIrq+1
    LDA wrchv : STA oldPrint
    LDA wrchv+1 : STA oldPrint+1
    LDA remv : STA oldRemove
    LDA remv+1 : STA oldRemove+1
    LDA #interrupt MOD 256 : STA irq1v
    LDA #interrupt DIV 256 : STA irq1v+1
    LDA #print MOD 256 : STA wrchv
    LDA #print DIV 256 : STA wrchv+1
    LDA #remove MOD 256 : STA remv
    LDA #remove DIV 256 : STA remv+1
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
    EQUS "PAGE=&1A00" : EQUB 13     \ Must be past lastByte, at the end
    EQUS "NEW" : EQUB 13
    EQUS "MODE1" : EQUB 13
.commandsEnd

\ ---- The interrupt handler. The OS has saved A already. It gets to do its own
\ work first, as if we weren't here: moving the sprite can take so long that the
\ next interrupt is waiting by then, and the OS would deal with that one instead.

.interrupt
    LDA ulaStatus : AND interruptMask : AND #4 : BEQ passOn
    LDA interruptMask : AND #&70 : BNE passOn
    TXA : PHA
    TYA : PHA
    LDA #1 : STA due
.osFirst
    LDA #osDone DIV 256 : PHA       \ The OS ends with RTI, which returns here
    LDA #osDone MOD 256 : PHA
    PHP
.passOn
    JMP (oldIrq)
.osDone
    LDA ulaStatus : AND #4 : BNE osFirst    \ It did another one; ours is next
    LDA due : BEQ finished  \ The OS let interrupts in for a while, and this was
    LDA #0 : STA due        \ done by one of those
    CLD
    LDA printing
    BNE later
    LDA editing : BEQ notEditing
    DEC editing             \ The OS may be moving the cursor: leave it off, but
    JMP drawingDone         \ not for ever
.notEditing
    JSR update
    JMP drawingDone
.later
    INC owed                \ Text is being printed: update when it is done
.drawingDone
    JSR readKeys
    JSR readJoystick
.finished
    PLA : TAY
    PLA : TAX
    LDA irqA
    RTI

\ ---- Every character BASIC and the OS print comes through here.

.print
    PHA
    TXA : PHA
    TYA : PHA
    PHP : SEI
    TSX : LDA &0104,X       \ The character, under Y, X and the flags
    JSR meets
    BCC leaveIt
    JSR takeOff
.leaveIt
    LDA #1 : STA printing
    PLP
    PLA : TAY
    PLA : TAX
    PLA
    JSR printIt
    PHA
    TXA : PHA
    TYA : PHA
    PHP : SEI
    LDA #0 : STA printing
    LDA owed : BEQ printed
    LDA #0 : STA owed
    JSR update
.printed
    PLP
    PLA : TAY
    PLA : TAX
    PLA
    RTS
.printIt
    JMP (oldPrint)

\ Will printing A meet the sprite? Returns C set if it may.
.meets
    LDX vduQueue : BNE mayMeet      \ Graphics commands can draw anywhere
    CMP #32 : BCC mayMeet           \ Control codes can scroll or clear
    CMP #127 : BCS mayMeet
    LDA vduStatus : AND #&60 : BNE mayMeet
    LDX textColumn                  \ Printing changes this cell, and the next
    CPX windowRight : BCS mayMeet   \ one, where the cursor goes
    LDA textRow
    CMP topRow : BCC misses
    CMP bottomRow : BEQ sameRow : BCS misses
.sameRow
    INX : CPX leftColumn : BCC misses
    DEX : CPX rightColumn : BEQ mayMeet : BCS misses
.mayMeet
    SEC
    RTS
.misses
    CLC
    RTS

\ ---- Every key taken from the keyboard buffer comes through here, and what
\ other buffers hold. X is the buffer, 0 for the keyboard. The key comes back
\ in A, with C clear, or C set if there was none.

.remove
    PHP
    CPX #0 : BNE removeNow
    PHA
    TYA : PHA
    SEI
    LDA editing
    BEQ notWaiting          \ If the OS is back for another key, it has finished
    LDA #0 : STA editing    \ with the arrow
    JSR takeOff
    JSR draw
.notWaiting
    PLA : TAY
    PLA
    LDX #0
.removeNow
    PLP
    JSR removeIt
    PHP
    BCS removed
    CPX #0 : BNE removed
    CMP #&8B : BCC removed  \ COPY and the arrows are &8B to &8F
    PHA
    TYA : PHA
    SEI
    JSR takeOff
    LDA #2 : STA editing
    PLA : TAY
    PLA
    LDX #0
.removed
    PLP
    RTS
.removeIt
    JMP (oldRemove)

\ ---- Movement. Call these with interrupts off.

\ Move it if it is time to, and draw it if it isn't there.
.update
    INC phase
    LDA phase : AND #1 : BNE updateHere     \ Move every second time
    JSR steer
.updateHere
    LDA drawn : BNE updated
    JMP draw
.updated
    RTS

.steer
    LDA held : BEQ updated
    LDX turn : AND axis,X : BNE steerAxis   \ Across and down take turns, if
    LDA held                                \ both are held
.steerAxis
    TAY
    LDA turn : EOR #1 : STA turn
    LDA line : PHA
    LDA line+1 : PHA
    TYA
    LSR A : BCS goLeft
    LSR A : BCS goRight
    LSR A : BCS goUp

    LDA y : CMP #yMax : BEQ steered
    CLC : ADC #step : STA y
    LDA drawn : BEQ steered
    JSR slideDown
    JMP steered
.goLeft
    LDA x : BEQ steered
    DEC x
    LDA drawn : BEQ steered
    JSR slideLeft
    JMP steered
.goRight
    LDA x : CMP #xMax : BEQ steered
    INC x
    LDA drawn : BEQ steered
    JSR slideRight
    JMP steered
.goUp
    LDA y : BEQ steered
    SEC : SBC #step : STA y
    LDA drawn : BEQ steered
    JSR slideUp
.steered
    JMP lineBack

.axis
    EQUB left+right, up+down

\ In all of these, X counts the sprite's bytes line by line, and `under` holds
\ the background it covers. To give a byte of the screen its new picture, take
\ the background, OR `solid` and EOR `flip`. ORing makes each of the sprite's
\ pixels 11, whatever was there. Then EORing with 01 makes yellow, colour 2 or
\ binary 10, and EORing with 11 makes black, 00. Transparent pixels have 00 in
\ both tables, which leaves them alone.

\ Slide a byte to the right. On each line, the byte it leaves gets its
\ background back; the other backgrounds move up one place in `under`; and the
\ background it moves onto is new.
.slideRight
    JSR oldPlace
    LDX #0
.rightLine
    LDY #0 : LDA under,X : STA (line),Y
    LDY #8 : LDA under+1,X : STA under,X : ORA solid,X : EOR flip,X : STA (line),Y
    LDY #16 : LDA under+2,X : STA under+1,X : ORA solid+1,X : EOR flip+1,X : STA (line),Y
    LDY #24 : LDA under+3,X : STA under+2,X : ORA solid+2,X : EOR flip+2,X : STA (line),Y
    LDY #32 : LDA under+4,X : STA under+3,X : ORA solid+3,X : EOR flip+3,X : STA (line),Y
    LDY #40 : LDA under+5,X : STA under+4,X : ORA solid+4,X : EOR flip+4,X : STA (line),Y
    LDY #48 : LDA (line),Y : STA under+5,X : ORA solid+5,X : EOR flip+5,X : STA (line),Y
    JSR nextLine
    CPX #size : BEQ rightEnd
    JMP rightLine
.rightEnd
    JMP findPlace

.slideLeft
    JSR findPlace
    LDX #0
.leftLine
    LDY #48 : LDA under+5,X : STA (line),Y
    LDY #40 : LDA under+4,X : STA under+5,X : ORA solid+5,X : EOR flip+5,X : STA (line),Y
    LDY #32 : LDA under+3,X : STA under+4,X : ORA solid+4,X : EOR flip+4,X : STA (line),Y
    LDY #24 : LDA under+2,X : STA under+3,X : ORA solid+3,X : EOR flip+3,X : STA (line),Y
    LDY #16 : LDA under+1,X : STA under+2,X : ORA solid+2,X : EOR flip+2,X : STA (line),Y
    LDY #8 : LDA under,X : STA under+1,X : ORA solid+1,X : EOR flip+1,X : STA (line),Y
    LDY #0 : LDA (line),Y : STA under,X : ORA solid,X : EOR flip,X : STA (line),Y
    JSR nextLine
    CPX #size : BEQ leftEnd
    JMP leftLine
.leftEnd
    RTS

\ Slide down: the lines it leaves at the top, then the lines it stays on, whose
\ backgrounds are `step` lines further on in `under`, then the new ones.
.slideDown
    JSR oldPlace
    LDX #0
    LDA #stepSize : STA stop
    JSR restoreLines
    LDX #0
.downLine
    LDY #0 : LDA under+stepSize,X : STA under,X : ORA solid,X : EOR flip,X : STA (line),Y
    LDY #8 : LDA under+stepSize+1,X : STA under+1,X : ORA solid+1,X : EOR flip+1,X : STA (line),Y
    LDY #16 : LDA under+stepSize+2,X : STA under+2,X : ORA solid+2,X : EOR flip+2,X : STA (line),Y
    LDY #24 : LDA under+stepSize+3,X : STA under+3,X : ORA solid+3,X : EOR flip+3,X : STA (line),Y
    LDY #32 : LDA under+stepSize+4,X : STA under+4,X : ORA solid+4,X : EOR flip+4,X : STA (line),Y
    LDY #40 : LDA under+stepSize+5,X : STA under+5,X : ORA solid+5,X : EOR flip+5,X : STA (line),Y
    JSR nextLine
    CPX #size-stepSize : BEQ downNew
    JMP downLine
.downNew
    LDA #size : STA stop
    JSR drawLines
    JMP findPlace

\ Slide up: the lines it leaves at the bottom, then the others from the bottom.
.slideUp
    LDA y : CLC : ADC #height
    JSR findLine
    LDX #size-stepSize
    LDA #size : STA stop
    JSR restoreLines
    LDA y : CLC : ADC #height-1
    JSR findLine
    LDX #size-width
.upLine
    LDY #0 : LDA under-stepSize,X : STA under,X : ORA solid,X : EOR flip,X : STA (line),Y
    LDY #8 : LDA under-stepSize+1,X : STA under+1,X : ORA solid+1,X : EOR flip+1,X : STA (line),Y
    LDY #16 : LDA under-stepSize+2,X : STA under+2,X : ORA solid+2,X : EOR flip+2,X : STA (line),Y
    LDY #24 : LDA under-stepSize+3,X : STA under+3,X : ORA solid+3,X : EOR flip+3,X : STA (line),Y
    LDY #32 : LDA under-stepSize+4,X : STA under+4,X : ORA solid+4,X : EOR flip+4,X : STA (line),Y
    LDY #40 : LDA under-stepSize+5,X : STA under+5,X : ORA solid+5,X : EOR flip+5,X : STA (line),Y
    JSR previousLine
    CPX #stepSize-width : BEQ upNew
    JMP upLine
.upNew
    JSR findPlace
    LDX #0
    LDA #stepSize : STA stop
    JMP drawLines

\ ---- Drawing. Call these with interrupts off.

\ Put back the background that the sprite covered, if it is on the screen.
.takeOff
    LDA drawn
    BEQ takenOff
    LDA line : PHA
    LDA line+1 : PHA
    JSR oldPlace
    LDX #0 : STX drawn
    LDA #size : STA stop
    JSR restoreLines
.lineBack                   \ Take `line` back from the stack, and return
    PLA : STA line+1
    PLA : STA line
.takenOff
    RTS

\ Draw the sprite where it wasn't, if this is a time and a mode for it.
.draw
    LDA screenMode
    CMP #1 : BNE takenOff
    LDA interruptMask : AND #&70 : BNE takenOff
    LDA line : PHA
    LDA line+1 : PHA
    JSR findPlace
    LDX #0
    LDA #size : STA stop
    JSR drawLines
    INC drawn
    JMP lineBack

\ Put back the background from byte X to `stop`.
.restoreLines
    LDY #0 : LDA under,X : STA (line),Y
    LDY #8 : LDA under+1,X : STA (line),Y
    LDY #16 : LDA under+2,X : STA (line),Y
    LDY #24 : LDA under+3,X : STA (line),Y
    LDY #32 : LDA under+4,X : STA (line),Y
    LDY #40 : LDA under+5,X : STA (line),Y
    JSR nextLine
    CPX stop : BNE restoreLines
    RTS

\ Keep the background, and draw over it, from byte X to `stop`.
.drawLines
    LDY #0 : LDA (line),Y : STA under,X : ORA solid,X : EOR flip,X : STA (line),Y
    LDY #8 : LDA (line),Y : STA under+1,X : ORA solid+1,X : EOR flip+1,X : STA (line),Y
    LDY #16 : LDA (line),Y : STA under+2,X : ORA solid+2,X : EOR flip+2,X : STA (line),Y
    LDY #24 : LDA (line),Y : STA under+3,X : ORA solid+3,X : EOR flip+3,X : STA (line),Y
    LDY #32 : LDA (line),Y : STA under+4,X : ORA solid+4,X : EOR flip+4,X : STA (line),Y
    LDY #40 : LDA (line),Y : STA under+5,X : ORA solid+5,X : EOR flip+5,X : STA (line),Y
    JSR nextLine
    CPX stop : BNE drawLines
    RTS

\ One line down, and X on by a line. Eight lines are consecutive bytes; the next
\ eight are a text line further on, 640 bytes, which may be past the end of
\ screen memory. It wraps round from &8000 to &3000.
.nextLine
    TXA : CLC : ADC #width : TAX
    LDA line : AND #7 : EOR #7 : BEQ nextTextLine
    INC line
    RTS
.nextTextLine
    LDA line : CLC : ADC #(640-7) MOD 256 : STA line
    LDA line+1 : ADC #(640-7) DIV 256
    BPL noWrap
    SEC : SBC #&50
.noWrap
    STA line+1
    RTS

\ One line up, and X back by a line.
.previousLine
    TXA : SEC : SBC #width : TAX
    LDA line : AND #7 : BEQ previousTextLine
    DEC line
    RTS
.previousTextLine
    LDA line : SEC : SBC #(640-7) MOD 256 : STA line
    LDA line+1 : SBC #(640-7) DIV 256
    CMP #&30 : BCS noWrapUp
    ADC #&50
.noWrapUp
    STA line+1
    RTS

\ The place it was last drawn.
.oldPlace
    LDA at : STA line
    LDA at+1 : STA line+1
    RTS

\ The screen address for x and y, in `line` and `at`, and the character cells
\ that the sprite touches there.
.findPlace
    LDA y : JSR findLine
    LDA line : STA at
    LDA line+1 : STA at+1
    LDA x : LSR A : STA leftColumn          \ A character is 2 bytes wide
    LDA x : CLC : ADC #width-1 : LSR A : STA rightColumn
    LDA y : LSR A : LSR A : LSR A : STA topRow
    LDA y : CLC : ADC #height-1 : LSR A : LSR A : LSR A : STA bottomRow
    RTS

\ The screen address of byte x on line A, in `line`: the start of the screen,
\ plus 640 for each text line, plus 8 for each byte across, plus the line within
\ the text line. The OS scrolls by moving the start.
.findLine
    STA lineNumber
    LDA #0 : STA line+1
    LDA x
    ASL A : ASL A : ROL line+1
    ASL A : ROL line+1
    STA line
    LDA lineNumber : AND #7
    ORA line : STA line
    LDA lineNumber : LSR A : LSR A : LSR A : LSR A  \ Half the text line, and
    TAY                                     \ its low bit in C, worth 128
    LDA #0 : ROR A
    ADC line : STA line
    TYA : ADC line+1 : STA line+1
    LDA lineNumber : LSR A : LSR A : AND #&FE       \ Twice the text line
    CLC : ADC line+1 : STA line+1
    LDA line : ADC screenStart : STA line
    LDA line+1 : ADC screenStart+1
    BPL onScreen
    SEC : SBC #&50
.onScreen
    STA line+1
    RTS

\ ---- Controls

\ The keyboard is read like memory at &8000-&BFFF, when paged in as ROM 8. Each
\ of 14 address lines selects a column of 4 keys if it is low.
.readKeys
    LDA #8 : STA ulaRom
    LDA &BFFE : AND #1 : ASL A : STA held           \ Right
    LDA &BFFD : TAY : AND #1 : ORA held : STA held  \ Left
    TYA : AND #2 : ASL A : ASL A : ORA held : STA held  \ Down
    LDA &BFFB : AND #2 : ASL A : ORA held : STA held    \ Up
    LDA #12 : STA ulaRom    \ The ULA wants this before some ROMs
    LDA romNumber : STA ulaRom
    RTS

\ Acorn's sticks read 255 at the left and top, 0 at the right and bottom.
.readJoystick
    LDA plus1
    BEQ noJoystick
    LDA #4                  \ Joystick 1, left and right
    LDX #left : LDY #right
    JSR readAxis
    LDA #5                  \ Joystick 1, up and down
    LDX #up : LDY #down
    JSR readAxis
.noJoystick
    RTS

\ Read channel A; add X to held if the stick is well to the high side, Y if low.
.readAxis
    STA adc
.converting
    BIT adcStatus           \ Bit 6 goes to V. It takes 40 microseconds
    BVS converting
    LDA adc
    CMP #192 : BCS high
    CMP #64 : BCS centred
    TYA : ORA held : STA held
.centred
    RTS
.high
    TXA : ORA held : STA held
    RTS

\ A Plus 1 is busy just after starting a conversion, and done soon after. With
\ nothing there, the status can't change like that.
.findPlus1
    LDA #0 : STA plus1
    SEI
    LDA #4 : STA adc
    BIT adcStatus
    BVC noPlus1
    LDX #50
.settle
    DEX : BNE settle
    BIT adcStatus
    BVS noPlus1
    INC plus1
.noPlus1
    CLI
    RTS

\ ---- Preparation: turn the drawing into the bytes of `solid` and `flip`. A byte
\ holds 4 pixels: their high bits, then their low bits. `solid` has both bits of
\ each pixel that isn't transparent. `flip` has the low bit of the yellow ones,
\ and both bits of the black ones. `solid` overwrites the start of the drawing,
\ behind where this is reading, so it can only be done once.

.prepare
    LDA prepared : BNE isPrepared
    INC prepared
    LDA line : PHA
    LDA line+1 : PHA
    LDA #drawing MOD 256 : STA line
    LDA #drawing DIV 256 : STA line+1
    LDX #0
.nextByte
    LDY #0 : STY covered : STY black
.nextPixel
    ASL covered : ASL black
    LDA (line),Y
    CMP #ASC"." : BEQ nextDone
    INC covered
    CMP #ASC"o" : BNE nextDone
    INC black
.nextDone
    INY : CPY #4 : BNE nextPixel
    LDA covered : ASL A : ASL A : ASL A : ASL A
    ORA covered : STA solid,X
    LDA black : ASL A : ASL A : ASL A : ASL A
    ORA covered : STA flip,X
    LDA line : CLC : ADC #4 : STA line
    BCC samePage
    INC line+1
.samePage
    INX : CPX #size : BNE nextByte
    PLA : STA line+1
    PLA : STA line
.isPrepared
    RTS

.oldIrq
    EQUW 0
.oldPrint
    EQUW 0
.oldRemove
    EQUW 0
.prepared
    EQUB 0                  \ Not 0 once the drawing has been turned into bytes
.covered
    EQUB 0
.black
    EQUB 0

\ The math paper: # is yellow, o is black, . is transparent.
.drawing
    EQUS "........oooooooo........"
    EQUS "......oo########oo......"
    EQUS ".....o############o....."
    EQUS "....o##############o...."
    EQUS "...o################o..."
    EQUS "..o##################o.."
    EQUS "..o##################o.."
    EQUS ".o####################o."
    EQUS ".o####################o."
    EQUS "o######################o"
    EQUS "o######################o"
    EQUS "o######################o"
    EQUS "o######################o"
    EQUS "o######################o"
    EQUS "o######################o"
    EQUS ".o####################o."
    EQUS ".o####################o."
    EQUS ".o####################o."
    EQUS "..o##################o.."
    EQUS "..o##################o.."
    EQUS "...o################o..."
    EQUS "...o################o..."
    EQUS "....o##############o...."
    EQUS ".....o############o....."
    EQUS "......o##########o......"
    EQUS ".......o########o......."
    EQUS "........o######o........"
    EQUS ".........o####o........."
    EQUS "..........o##o.........."
    EQUS ".........o####o........."
    EQUS ".........ooo#oo........."
    EQUS "...........o#o.........."
    EQUS "............o#o........."
    EQUS "............o#o........."
    EQUS "...........o#o.........."
    EQUS "..........o#o..........."
    EQUS "..........o#o..........."
    EQUS "...........o#o.........."
    EQUS "............o#o........."
    EQUS ".............o.........."

.end                        \ The rest is filled in as it runs. Most of it goes
                            \ over the drawing, which is only needed once
solid = drawing             \ Which pixels the sprite covers
under = drawing+size        \ The background under it
variables = under+size
x = variables               \ Position: bytes across,
y = variables+1             \ and lines down
at = variables+2            \ Where the sprite is on the screen, 2 bytes
drawn = variables+4         \ Not 0 while it is there
printing = variables+5      \ Not 0 while the OS is printing
owed = variables+6          \ Not 0 if the interrupt came while printing
editing = variables+7       \ Not 0 while the OS deals with an arrow or COPY
phase = variables+8         \ Counts updates; it moves on the even ones
turn = variables+9          \ The direction to try first: 0 across, 1 up or down
leftColumn = variables+10   \ The character cells it touches
rightColumn = variables+11
topRow = variables+12
bottomRow = variables+13
held = variables+14         \ Controls held: left, right, up, down bits
plus1 = variables+15        \ Not 0 if there is a Plus 1
stop = variables+16         \ Where restoreLines and drawLines stop
lineNumber = variables+17
due = variables+18          \ Not 0 while this frame's update is still to do
flip = end                  \ What gives the pixels their colours
lastByte = flip+size
