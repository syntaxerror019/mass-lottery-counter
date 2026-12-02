from ultralytics import YOLO
import torch
print("CUDA:", torch.cuda.is_available(), torch.cuda.get_device_name(0) if torch.cuda.is_available() else "")
model = YOLO("yolo11n.pt")
model.train(
    data="/home/miles/Documents/mass-lottery/data.yaml",
    epochs=200,
    imgsz=640,
    batch=4,
    device=0,
    workers=8,
    patience=60,
    project="/home/miles/Documents/mass-lottery/runs",
    name="ticket_yolo11n",
    exist_ok=True,
    seed=0,
    plots=True,
    verbose=True,
)
