<p align="center">
  <img src="android-app/branding/app-logo.png" width="128" alt="Mass Lottery Counter app icon">
</p>

# Massachusetts Lottery Counter App
An android app to help keep track of how much money is left on each lottery book

## About
As a Stop and Shop service desk manager, I find it tedious to count all the lottery tickets manually to keep track of how much value is left in each stack. I developed this android app as a way to help speed up this task

## How it works
A custom YOLOv11 model I trained finds the TKT # box on each lottery ticket from the phone's camera. This box is then cropped and fed into Google ML kit (local optical character recognition (OCR)) and spits out the number of tickets left in the book. The user then simply confirms how much that ticket is worth in dollar value (1, 2, 5, 10, 20, 30, 50 dollars) and it is automatically appended and accounted for in the app.



## How to install it?
You can build it yourself by cloning this repository and opening android studio, or you can download & install the APK right to your device. Check out the releases tab for the APK. 

This has been tested on a Google Pixel 5, and it should work on most other android versions and devices however it is technically untested.

<p align="center">
  <img src="screenshots/ticket.webp" width="320" alt="Lottery ticket showing the TKT # number">
</p>

<p align="center">
  <img src="screenshots/scan-ticket.webp" width="280" alt="Scanning a lottery ticket with the app">
  <img src="screenshots/total-tickets.webp" width="280" alt="Reviewing the total ticket value">
</p>

## Demo Video!

<video controls>
<source src="https://assets.mileshilliard.com/mass-lottery-counter/demo.mp4" type="video/mp4">
</video>